package com.fa.infra.config;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@code sys_config} 的只读访问入口（带短缓存）。
 *
 * <p>为什么需要它：此前各模块要么写死常量（CheckinService 的 PASS_THRESHOLD），
 * 要么各自查库各自缓存（AgentLevelService）。阈值的事实来源是库里那一行，
 * 代码里的常量只能是<b>兜底默认值</b>——否则标定脚本改了库、服务却不认，
 * FAR/FRR 的标定结论就和线上行为脱节了。
 *
 * <p>缓存 15 秒：签到 commit 是热点路径（一个班几十人几秒内集中提交），
 * 每次都查 sys_config 没有必要；而阈值变更本来就是低频的标定动作，
 * 15 秒生效足够。库不可达时保留上一份快照，首次失败则全部走默认值——
 * 配置读取失败不能把签到主链路打挂。
 *
 * <p>类型解析失败（例如库里被写成 "0.4x"）同样回落默认值并告警，而不是抛异常。
 */
@Component
public class SysConfigReader {

    private static final Logger log = LoggerFactory.getLogger(SysConfigReader.class);
    static final long CACHE_MILLIS = 15_000L;
    public static final String INVALIDATE_CHANNEL = "fa:sys:config";

    private final JdbcTemplate jdbc;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final AtomicLong loadedAt = new AtomicLong(0);
    private volatile Map<String, String> cached = Map.of();

    public SysConfigReader(JdbcTemplate jdbc) {
        this(jdbc, null);
    }

    @Autowired
    public SysConfigReader(JdbcTemplate jdbc, ObjectProvider<StringRedisTemplate> redisProvider) {
        this.jdbc = jdbc;
        this.redisProvider = redisProvider;
    }

    /** 原始字符串值；缺 key 返回 null。 */
    public String raw(String key) {
        return snapshot().get(key);
    }

    public BigDecimal decimal(String key, BigDecimal fallback) {
        String v = raw(key);
        if (v == null || v.isBlank()) {
            return fallback;
        }
        try {
            return new BigDecimal(v.trim());
        } catch (NumberFormatException e) {
            log.warn("sys-config-bad-decimal key={} value={}，使用默认值 {}", key, v, fallback);
            return fallback;
        }
    }

    public double dbl(String key, double fallback) {
        return decimal(key, BigDecimal.valueOf(fallback)).doubleValue();
    }

    public int integer(String key, int fallback) {
        String v = raw(key);
        if (v == null || v.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            log.warn("sys-config-bad-int key={} value={}，使用默认值 {}", key, v, fallback);
            return fallback;
        }
    }

    /** 让下一次读取强制回源（本地）。 */
    public void invalidate() {
        loadedAt.set(0);
    }

    /** 配置写接口提交后调用：本地立即失效，并通过 Redis Pub/Sub 通知其他 Java 实例。 */
    public void invalidateCluster() {
        invalidate();
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis != null) {
            try {
                redis.convertAndSend(INVALIDATE_CHANNEL, "1");
            } catch (RuntimeException e) {
                log.warn("sys-config-cluster-invalidate-failed err={}", e.getMessage());
            }
        }
    }

    Map<String, String> snapshot() {
        long now = System.currentTimeMillis();
        if (now - loadedAt.get() > CACHE_MILLIS) {
            synchronized (this) {
                if (now - loadedAt.get() > CACHE_MILLIS) {
                    Map<String, String> fresh = load();
                    if (fresh != null) {
                        cached = fresh;
                    }
                    // 失败也推进时间戳：库挂掉时不要让每个请求都去撞一次超时
                    loadedAt.set(now);
                }
            }
        }
        return cached;
    }

    private Map<String, String> load() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT config_key, config_value FROM sys_config");
            Map<String, String> m = new HashMap<>(rows.size() * 2);
            for (Map<String, Object> row : rows) {
                Object k = row.get("config_key");
                Object v = row.get("config_value");
                if (k != null && v != null) {
                    m.put(String.valueOf(k), String.valueOf(v));
                }
            }
            return Map.copyOf(m);
        } catch (RuntimeException e) {
            log.warn("sys-config-load-failed，沿用上一份快照（{} 项）", cached.size(), e);
            return null;
        }
    }
}
