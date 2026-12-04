package com.fa.org.api;

import com.fa.infra.config.SysConfigReader;
import com.fa.org.infra.VectorCrypto;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Blob;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 人脸向量快照（CR-002，2026-11-19 批准；CR-031 增补条件请求与阈值下发）。
 *
 * <p>放在 fa-org 而不是独立模块：face_vector 与 student 都是组织域数据，
 * 读取它们的条件（学生必须 ACTIVE）也是业务规则，不该散到别处。
 *
 * <p><b>只读</b>。写入 face_vector 的是 Java 的审核流程（WP-08 之后的 enroll 落库），
 * 这里只做 SELECT，不提供任何写端点——单一写入口原则在内部接口里同样成立。
 *
 * <p>返回的是<b>全量快照</b>而不是增量游标：删除传播靠下一次替换天然覆盖，
 * 快照对 Python 侧的状态漂移还有自愈作用。
 *
 * <p><b>条件请求（CR-031）</b>：全量快照的代价随规模线性增长——5000 名学生 × 5 条样本
 * 约 70MB base64，且<b>每个 face worker 各拉一份</b>、每 60 秒一次，而绝大多数周期里
 * 数据根本没变。所以先用一条聚合 SQL 算指纹（只扫 id 索引，不读 BLOB、不解密），
 * 指纹与 If-None-Match 相同直接回 304。
 * 指纹为什么可靠：face_vector 只有 INSERT / DELETE（无原地 UPDATE），
 * 学生归档/恢复经 JOIN 体现为行集变化；行集变化必然改变 (count, max, sum, xor) 之一。
 * 阈值也参与指纹——标定脚本改了 PASS_THRESHOLD，Python 下个周期就能拿到。
 *
 * <p><b>阈值下发（CR-031）</b>：响应附带 {@code thresholds}（PASS / MARGIN），
 * Python 1:N 判定与 Java commit 复核读同一份 sys_config，消除两边各写一份常量的漂移风险。
 * 字段是加法式的：旧版 Python 忽略它，行为不变。
 *
 * <p>embedding 在库里是 AES-256-GCM 密文（CR-012），本类是<b>解密边界</b>：
 * 出库即还原明文，Python 侧协议不变；密文不出 MySQL 边界。
 */
@RestController
public class InternalVectorController {

    static final BigDecimal DEFAULT_PASS = new BigDecimal("0.45");
    static final BigDecimal DEFAULT_MARGIN = new BigDecimal("0.06");
    static final int DEFAULT_MULTI_FACE_MIN_PX = 90;

    private record CachedSnapshot(String etag, List<Map<String, Object>> vectors) {}

    private final JdbcTemplate jdbc;
    private final VectorCrypto vectorCrypto;
    private final SysConfigReader sysConfig;
    // 单槽快照缓存（按 etag 命中）：4 个 face worker 冷启动或新脸审核通过后同时来拉，
    // 只有第一个请求真正读 BLOB + AES-GCM 解密，其余直接复用结果；etag 一变旧对象立即释放。
    private final AtomicReference<CachedSnapshot> snapshotCache = new AtomicReference<>();

    public InternalVectorController(JdbcTemplate jdbc, VectorCrypto vectorCrypto,
                                    SysConfigReader sysConfig) {
        this.jdbc = jdbc;
        this.vectorCrypto = vectorCrypto;
        this.sysConfig = sysConfig;
    }

    @GetMapping("/internal/face/vectors")
    public ResponseEntity<Map<String, Object>> snapshot(
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        BigDecimal pass = sysConfig.decimal("PASS_THRESHOLD", DEFAULT_PASS);
        BigDecimal margin = sysConfig.decimal("MARGIN_THRESHOLD", DEFAULT_MARGIN);
        int multiFaceMinPx = sysConfig.integer("MULTI_FACE_MIN_PX", DEFAULT_MULTI_FACE_MIN_PX);

        String etag = fingerprint(pass, margin, multiFaceMinPx);
        if (etag != null && matches(ifNoneMatch, etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(etag).build();
        }

        CachedSnapshot hit = snapshotCache.get();
        List<Map<String, Object>> vectors;
        if (etag != null && hit != null && etag.equals(hit.etag())) {
            vectors = hit.vectors();
        } else {
            vectors = List.copyOf(loadVectors());
            if (etag != null) {
                snapshotCache.set(new CachedSnapshot(etag, vectors));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("count", vectors.size());
        body.put("serverTime", java.time.OffsetDateTime.now().toString());
        body.put("thresholds", Map.of(
                "passThreshold", pass.doubleValue(),
                "marginThreshold", margin.doubleValue(),
                "multiFaceMinPx", multiFaceMinPx));
        body.put("vectors", vectors);
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if (etag != null) {
            ok.eTag(etag);
        }
        return ok.body(body);
    }

    /** 快照指纹；指纹查询失败返回 null（退化为每次全量，与旧行为一致）。 */
    String fingerprint(BigDecimal pass, BigDecimal margin, int multiFaceMinPx) {
        try {
            String agg = jdbc.query("""
                    SELECT COUNT(*), COALESCE(MAX(fv.id), 0), COALESCE(SUM(fv.id), 0),
                           COALESCE(BIT_XOR(fv.id), 0)
                    FROM face_vector fv
                    JOIN student s ON s.id = fv.student_id
                    WHERE s.status = 'ACTIVE'
                    """, rs -> rs.next()
                    ? rs.getLong(1) + ":" + rs.getLong(2) + ":" + rs.getString(3) + ":" + rs.getLong(4)
                    : "0:0:0:0");
            return etagOf(agg + "|" + pass.stripTrailingZeros().toPlainString()
                    + "|" + margin.stripTrailingZeros().toPlainString()
                    + "|" + multiFaceMinPx);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static String etagOf(String material) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return "\"v1-" + HexFormat.of().formatHex(h, 0, 12) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean matches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank()) {
            return false;
        }
        for (String candidate : ifNoneMatch.split(",")) {
            String c = candidate.trim();
            if (c.startsWith("W/")) {
                c = c.substring(2);
            }
            if (c.equals(etag)) {
                return true;
            }
        }
        return false;
    }

    private List<Map<String, Object>> loadVectors() {
        // JOIN student 且 status=ACTIVE：学生被删除或归档后，向量自然从快照里消失。
        // 这一条 join 是业务规则，漏掉的话被归档学生仍然能被 1:N 认出来。
        //
        // ★ 用 ResultSetExtractor（lambda 返回值）而不是 RowCallbackHandler（void）：
        //   两者的 lambda 写法几乎一样，但语义不同——RowCallbackHandler 是逐行回调、
        //   游标停在当前行；按「while(rs.next())」写会把自己唯一的行跳过。
        //   这正是第一次跑就 count=0 的原因。
        return jdbc.query("""
                SELECT fv.student_id, fv.dim, fv.quality_score, fv.embedding
                FROM face_vector fv
                JOIN student s ON s.id = fv.student_id
                WHERE s.status = 'ACTIVE'
                """,
                rs -> {
                    List<Map<String, Object>> list = new ArrayList<>();
                    while (rs.next()) {
                        Blob blob = rs.getBlob("embedding");
                        int dim = rs.getInt("dim");
                        byte[] stored = blob.getBytes(1, (int) blob.length());
                        // CR-012 解密边界：密文行还原明文，存量明文行原样通过（VectorCrypto 兼容逻辑）
                        byte[] bytes = vectorCrypto.decrypt(stored, dim * Float.BYTES);
                        list.add(Map.of(
                                "studentId", rs.getLong("student_id"),
                                "vector", Base64.getEncoder().encodeToString(bytes),
                                "dim", dim,
                                "qualityScore", rs.getDouble("quality_score")));
                    }
                    return list;
                });
    }
}
