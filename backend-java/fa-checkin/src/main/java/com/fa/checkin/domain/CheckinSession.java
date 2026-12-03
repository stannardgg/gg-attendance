package com.fa.checkin.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Data;

/**
 * 签到会话 = 班级 × 课程。
 *
 * <p>两个字段都必填，但职责完全不同：classId 决定应到名单，courseId 只用于统计口径（D7）。
 * 不要在这里加任何「课程属于班级」的推导——v2.0 不存在那种关系。
 */
@Data
@TableName("checkin_session")
public class CheckinSession {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long classId;
    private Long courseId;
    private Long teacherId;
    private String title;

    /** ACTIVE / CLOSED / CANCELLED */
    private String status;

    private LocalDateTime startAt;
    private LocalDateTime endAt;

    /** 超过 start_at + lateAfterSec 签到即判 LATE */
    private Integer lateAfterSec;

    /**
     * 已停用（CR-013 取消二维码入口）。
     *
     * <p>列还在，因为 V1 DDL 已冻结、删列要新迁移，而它对业务已零价值；
     * 保留字段只为让 MyBatis-Plus 的查询不因未知列报错，业务代码不得读写。
     */
    @Deprecated
    private Integer qrEpoch;

    private Boolean allowAppeal;
    private LocalDateTime closedAt;
    private LocalDateTime createdAt;

    // ---------------- 地理围栏（CR-030） ----------------

    /** 教师发起时的纬度（WGS84）。为空表示本场未设锚点。 */
    private BigDecimal anchorLat;

    /** 教师发起时的经度（WGS84）。 */
    private BigDecimal anchorLng;

    /** 教师端自报精度（米），仅留痕，不参与判定。 */
    private Integer anchorAccuracyM;

    /** 锚点原始坐标系留痕：WGS84 / GCJ02。业务判定一律用已归一的 anchorLat/Lng。 */
    private String anchorCoordSystem;

    private LocalDateTime anchorAt;

    /** 允许签到半径（米）。 */
    private Integer radiusM;

    /** 是否强制校验位置。0 时只记录学生位置，不拦截。 */
    private Boolean locationRequired;
}
