package com.fa.org.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * 管理端实时变更广播（/api/v1/admin/live）。
 *
 * <p>与 fa-checkin 的 LiveBroadcaster 同一套朴素实现（这里没有 session 维度，
 * 就是全局一个连接集合）：只有一种客户端（管理页）、只有变更通知、没有订阅
 * 语义要协商，不引入 STOMP。
 *
 * <p>多实例扩展（CR-031）：接入 Redis Pub/Sub 频道 {@value #CHANNEL}。
 * 发布方把序列化好的 JSON 投递给 Redis，所有在线节点（含自身）经订阅回调
 * 推送给各自的本地连接集合；单测或 Redis 故障时直接走本地投递。
 *
 * <p>广播失败<b>不影响业务</b>：异常吞掉只记日志。数据变更本身已经提交，
 * 推送只是优化——前端掉线时下次 refetch 仍能拿到新数据。
 */
@Component
public class AdminChangeBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(AdminChangeBroadcaster.class);
    public static final String CHANNEL = "fa:ws:admin";

    private final Set<WebSocketSession> subscribers = ConcurrentHashMap.newKeySet();
    private final ObjectMapper mapper;
    private final ObjectProvider<StringRedisTemplate> redisProvider;

    public AdminChangeBroadcaster(ObjectMapper mapper) {
        this(mapper, null);
    }

    @Autowired
    public AdminChangeBroadcaster(ObjectMapper mapper,
                                  ObjectProvider<StringRedisTemplate> redisProvider) {
        this.mapper = mapper;
        this.redisProvider = redisProvider;
    }

    public void subscribe(WebSocketSession session) {
        subscribers.add(session);
    }

    public void unsubscribe(WebSocketSession session) {
        subscribers.remove(session);
    }

    public int subscriberCount() {
        return subscribers.size();
    }

    /** 广播一个变更事件。type 如 EVT_STUDENT_CHANGED，scope 如 student:12。 */
    public void broadcast(AdminChangeEvent event) {
        StringRedisTemplate redis = redisProvider == null ? null : redisProvider.getIfAvailable();
        if (redis == null && subscribers.isEmpty()) {
            return;
        }
        String text;
        try {
            text = mapper.writeValueAsString(Map.of(
                    "type", event.type(),
                    "scope", event.scope(),
                    "serverTime", OffsetDateTime.now().toString()));
        } catch (Exception e) {
            log.error("admin-ws-serialize-failed type={}", event.type(), e);
            return;
        }
        if (redis != null) {
            try {
                redis.convertAndSend(CHANNEL, text);
                return;
            } catch (RuntimeException e) {
                log.warn("admin-ws-redis-publish-failed，回退本地广播 reason={}", e.getMessage());
            }
        }
        deliverLocal(text);
    }

    /** 投递给本机连接的 WebSocket 会话（Redis 订阅回调或本地降级入口）。 */
    public void deliverLocal(String text) {
        if (subscribers.isEmpty()) {
            return;
        }
        for (WebSocketSession s : subscribers) {
            if (!s.isOpen()) {
                subscribers.remove(s);
                continue;
            }
            try {
                // 同一 session 的并发发送会抛 IllegalStateException，故加锁
                synchronized (s) {
                    s.sendMessage(new TextMessage(text));
                }
            } catch (IOException | IllegalStateException e) {
                log.warn("admin-ws-send-failed reason={}", e.getMessage());
                subscribers.remove(s);
            }
        }
    }
}
