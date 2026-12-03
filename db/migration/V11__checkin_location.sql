-- =====================================================================
-- CR-030 签到地理围栏
--
-- 设计要点（详见 docs/change-request/CR-030-geofence-checkin.md）：
--   1. 坐标基准统一为 WGS84。客户端若给 GCJ-02（高德/腾讯系），入口处即换算，
--      入库只存一种坐标系；anchor_coord_system 仅留痕，供排查偏移类问题。
--   2. 教师锚点存会话行，不加外键（项目既有约定：不建物理外键）。
--      锚点为空 + location_required=1 的组合由服务层拒绝，不靠 DDL。
--   3. 学生位置单独一表，唯一键 (session_id, student_id)：
--      学生可能反复领票，位置以最后一次成功换票为准，不产生多行。
--   4. attendance 不加列：导出固定 8 列是业主口径，位置属于审计数据，
--      放独立表既不污染导出，也不改 V1 冻结的 DDL。
-- =====================================================================

ALTER TABLE `checkin_session`
  ADD COLUMN `anchor_lat`           DECIMAL(9,6) NULL     COMMENT '教师发起时的纬度（WGS84）',
  ADD COLUMN `anchor_lng`           DECIMAL(9,6) NULL     COMMENT '教师发起时的经度（WGS84）',
  ADD COLUMN `anchor_accuracy_m`    SMALLINT     NULL     COMMENT '教师端自报定位精度（米）',
  ADD COLUMN `anchor_coord_system`  VARCHAR(8)   NOT NULL DEFAULT 'WGS84'
                                    COMMENT '锚点原始坐标系留痕：WGS84 / GCJ02',
  ADD COLUMN `anchor_at`            DATETIME(3)  NULL     COMMENT '锚点采集时间',
  ADD COLUMN `radius_m`             INT          NOT NULL DEFAULT 200
                                    COMMENT '允许签到半径（米），服务层限制 20~1000',
  ADD COLUMN `location_required`    TINYINT(1)   NOT NULL DEFAULT 1
                                    COMMENT '是否强制校验位置；0 时仅记录不拦截';

CREATE TABLE `checkin_location` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT,
  `session_id`   BIGINT       NOT NULL,
  `student_id`   BIGINT       NOT NULL,
  `lat`          DECIMAL(9,6) NOT NULL COMMENT '学生纬度（已归一到 WGS84）',
  `lng`          DECIMAL(9,6) NOT NULL COMMENT '学生经度（已归一到 WGS84）',
  `accuracy_m`   SMALLINT     NULL     COMMENT '客户端自报精度，可能为空',
  `distance_m`   INT          NULL     COMMENT '到教师锚点的直线距离（Haversine）',
  `coord_system` VARCHAR(8)   NOT NULL DEFAULT 'WGS84' COMMENT '原始坐标系留痕',
  `created_at`   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cl_session_student` (`session_id`, `student_id`),
  KEY `idx_cl_student` (`student_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  COMMENT='学生签到位置（审计/申诉取证），一个会话一人一行';
