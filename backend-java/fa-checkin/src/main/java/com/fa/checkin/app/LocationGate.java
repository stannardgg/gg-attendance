package com.fa.checkin.app;

import com.fa.checkin.api.dto.CheckinDtos;
import com.fa.checkin.domain.CheckinSession;
import com.fa.common.error.BizException;
import com.fa.common.error.ErrorCode;
import com.fa.common.geo.GeoMath;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 签到地理围栏（CR-030）。
 *
 * <p>判定分三步，顺序即防御深度：
 * <ol>
 *   <li>坐标归一（GCJ-02 → WGS84）。混用坐标系会产生 300~700m 的系统偏移，
 *       比绝大多数半径阈值都大——这一步错了，后面算得再准也没有意义；</li>
 *   <li>精度门槛。客户端自报 accuracy 超过阈值时，既不能放行也不能判出界，
 *       直接要求学生换位置重试；</li>
 *   <li>Haversine 距离 ≤ radius_m。</li>
 * </ol>
 *
 * <p><b>只做「服务端算距离」，不调用任何在线地图服务</b>。定位是签到主链路的
 * 硬门禁，不能因为第三方限流、超时或断网而放过/误杀一整班学生；逆地理编码
 * （把坐标变成「教学楼 A」）是展示需求，走 MCP，失败只影响文案，不影响判定。
 *
 * <p><b>这不是身份认证</b>：浏览器定位可被开发者工具伪造，位置只作为「人在现场」的
 * 弱证据与事后审计线索，不能替代刷脸，也不能作为处分学生的唯一依据。
 */
@Service
public class LocationGate {

    private static final Logger log = LoggerFactory.getLogger(LocationGate.class);

    private final JdbcTemplate jdbc;
    private final int maxAccuracyM;

    public LocationGate(JdbcTemplate jdbc,
                        @Value("${app.checkin.max-location-accuracy-m:100}") int maxAccuracyM) {
        this.jdbc = jdbc;
        this.maxAccuracyM = maxAccuracyM;
    }

    /** 归一到 WGS84 后的学生位置。 */
    public record Fix(double lat, double lng, Integer accuracyM, String coordSystem) {
    }

    public Fix normalize(CheckinDtos.LocationReq req) {
        double lat = req.lat().doubleValue();
        double lng = req.lng().doubleValue();
        // Bean Validation 已在 Controller 层拦过；这里是内部调用（如批量导入）的最后一道
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw new BizException(ErrorCode.LOCATION_UNAVAILABLE, "坐标超出合法范围");
        }
        String system = req.coordSystem();
        if (system != null && !system.isBlank()
                && !"WGS84".equalsIgnoreCase(system) && !"GCJ02".equalsIgnoreCase(system)) {
            // 不拒绝：未知坐标系按 WGS84 处理，但必须留下痕迹，否则偏移问题无从查起
            log.warn("location-unknown-coord-system system={}", system);
        }
        double[] wgs = GeoMath.toWgs84(lat, lng, system);
        return new Fix(wgs[0], wgs[1], req.accuracyM(),
                system == null ? "WGS84" : system.toUpperCase());
    }

    /**
     * 校验学生位置并落审计行。
     *
     * <p>会话未开启校验时只记录不拦截：位置数据对申诉取证仍然有价值，
     * 但「老师没要求」不能变成「学生被拦」。
     */
    public void enforce(CheckinSession session, CheckinDtos.LocationReq req, long studentId) {
        boolean required = !Boolean.FALSE.equals(session.getLocationRequired());
        if (req == null) {
            if (required) {
                throw new BizException(ErrorCode.LOCATION_UNAVAILABLE);
            }
            return;
        }

        Fix fix = normalize(req);
        if (fix.accuracyM() != null && fix.accuracyM() > maxAccuracyM) {
            // 精度太差时距离没有意义：30m 的误差可以把隔壁楼的人算进范围，也能把教室里的人算出去
            throw new BizException(ErrorCode.LOCATION_INACCURATE);
        }

        Integer distance = null;
        if (session.getAnchorLat() != null && session.getAnchorLng() != null) {
            distance = (int) Math.round(GeoMath.distanceMeters(
                    session.getAnchorLat().doubleValue(), session.getAnchorLng().doubleValue(),
                    fix.lat(), fix.lng()));
        }

        if (required) {
            if (distance == null) {
                // 创建时已强制要求锚点，走到这里说明历史数据或人工改库。
                // 拦学生没有意义（他也修不了），记录后放行，由运维补齐锚点。
                log.warn("location-anchor-missing sessionId={} —— 会话要求校验但无锚点，本次放行",
                        session.getId());
            } else if (distance > radiusOf(session)) {
                log.info("location-rejected sessionId={} studentId={} distance={}m radius={}m",
                        session.getId(), studentId, distance, radiusOf(session));
                throw new BizException(ErrorCode.LOCATION_OUT_OF_RANGE);
            }
        }

        recordFix(session.getId(), studentId, fix, distance);
    }

    /** 会话半径，缺省 200m；DDL 有默认值，这里兜住 MyBatis 读到 null 的情况。 */
    public int radiusOf(CheckinSession session) {
        return session.getRadiusM() == null ? 200 : session.getRadiusM();
    }

    /**
     * 一个会话一人一行：学生票据过期后重新 join 是常态，位置以最后一次成功换票为准。
     * 用 upsert 而不是先删后插，避免并发 join 时两条 INSERT 撞唯一键。
     */
    private void recordFix(long sessionId, long studentId, Fix fix, Integer distance) {
        jdbc.update("""
                INSERT INTO checkin_location
                    (session_id, student_id, lat, lng, accuracy_m, distance_m, coord_system)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    lat = VALUES(lat), lng = VALUES(lng), accuracy_m = VALUES(accuracy_m),
                    distance_m = VALUES(distance_m), coord_system = VALUES(coord_system),
                    created_at = CURRENT_TIMESTAMP(3)
                """, sessionId, studentId,
                BigDecimal.valueOf(fix.lat()).setScale(6, RoundingMode.HALF_UP),
                BigDecimal.valueOf(fix.lng()).setScale(6, RoundingMode.HALF_UP),
                fix.accuracyM(), distance, fix.coordSystem());
    }
}
