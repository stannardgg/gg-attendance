# CR-031 技术架构与性能四向优化

- 状态：已实现（待验收）
- 影响面：`backend-java`（fa-infra / fa-org / fa-checkin / fa-bootstrap / fa-auth / fa-system）、
  `face-service-python`、`agent-service`、`deploy`、`contracts`、`admin-web`、`mobile-web`
- 迁移：无（沿用 `V11__checkin_location.sql`；阈值仍写 `sys_config` 既有键）
- 关联：CR-002（向量全量快照）、CR-030（地理围栏 / geo-mcp）

## 1. 需求与结论

需求来自上线前评审的四个方向：配置漂移、人脸链路延迟与误拒、多实例部署的广播失联、缺可观测性与生产密钥门禁。

| 方向 | 结论 |
| --- | --- |
| 配置同源 | 新增 `SysConfigReader` 统一读 `sys_config`，Java 侧删掉硬编码阈值，15s 缓存 + 提交后失效 |
| 人脸推理与检索 | 快照走 `ETag/304`；索引改向量化聚合；检索按本场应到名单收敛；ORT 线程按 worker 均分；挑战帧减少无效 ArcFace |
| 多实例广播 | Redis Pub/Sub 分发，无 Redis 自动回退本机投递；geo-mcp 改为构建期预装，去掉启动期 `npx -y` |
| 可观测与安全 | Java `/actuator/prometheus` + Python `/internal/metrics`；`ProductionSecurityGuard` 生产默认密钥 fail-closed |

三条不变量贯穿全部改动：**阈值事实源在库不在代码**、**判定口径不因优化而变**、**降级不得静默放宽门禁**。

## 2. 配置同源化

### 2.1 问题

同一阈值存在三份来源：`CheckinService` 的常量、`sys_config` 表里的标定值、以及 Python 侧的 `settings`。
标定脚本改库后 Java 仍按常量判定，FAR/FRR 标定结论与线上行为脱节；`CheckinAttemptService` 的重试上限同理。

### 2.2 实现

`SysConfigReader`（fa-infra）：

- 15 秒 TTL 缓存。签到 commit 是热点路径（一个班数十人秒级集中提交），逐次查库无必要；
  阈值变更是低频标定动作，15 秒生效足够。
- 写路径在事务提交后失效本机缓存，并经 `fa:sys:config` 频道广播让其他实例失效。
- 库不可达时保留上一份快照；首次失败全部回落调用方传入的默认值；类型解析失败（如 `"0.4x"`）同样回落并告警。
  **配置读取失败不能把签到主链路打挂**。

接入点：

| 调用方 | 原状 | 现状 |
| --- | --- | --- |
| `CheckinService.passThreshold()` | 硬编码 0.45 | 读 `sys_config`，默认 0.45 |
| `CheckinAttemptService.maxRetry()` | 硬编码 3 | 读 `app.checkin.max-retry`，默认 3 |
| `InternalVectorController` | 直接查库无缓存 | 经 `SysConfigReader`，并与向量快照同一份阈值下发 |

`VectorSync` 把 `passThreshold` / `marginThreshold` / `multiFaceMinPx` 一并下发 Python，双端阈值由同一次响应携带，消除漂移。

### 2.3 边界

不引入配置中心（Nacos/Apollo）：单库单源已满足同源要求，且项目要求可离线部署、零外部依赖。

## 3. 人脸推理与检索

### 3.1 快照条件请求

`GET /internal/face/vectors` 增补：

- **ETag** = SHA-256( 表行指纹 | pass | margin | multiFaceMinPx )。
  指纹取 `COUNT(*)`、`MAX(id)`、`SUM(id)`、`BIT_XOR(id)` 聚合（仅 ACTIVE 学生），
  软删除、新增、换向量都会改变聚合值。
- `If-None-Match` 命中即 `304 Not Modified`，不读 BLOB、不解密。
- **单槽快照缓存**：4 个 face worker 冷启动或新脸审核通过后会同时来拉，
  只有首个请求真正解密，其余按 ETag 复用；ETag 变化立即替换旧对象。
- 指纹查询异常返回 `null`，退化为每次全量——与旧行为一致，不引入新故障点。

### 3.2 索引与检索

| 改动 | 说明 |
| --- | --- |
| 向量化聚合 | 按 `studentId` 稳定排序后记 `starts/ends`，`np.maximum.reduceat` 一次完成「按学生取最大」，`argpartition` 取 top2；替代 25000 次/请求的逐行字典操作 |
| 会话子集检索 | 新增 `/internal/sessions/{id}/expected-ids`（`session_expected` 冻结名单）；`search_top2(candidate_ids=...)` 只对候选行做点积 |
| 身份校验 | `finish` 仍校验 `sid == student_id`；候选集只是缩小搜索范围，**不放宽身份判定** |
| 降级 | Java 不可达或无数据时 `_expected_ids` 返回 `None`，退回全库检索，签到不因此失败 |

收益有两层：全校 1:N 收敛为本班 1:K（万级 → 几十人）；跨班相似脸不再参与 margin 比较，
减少「同班外长得像的同学」造成的 FA-4005 误拒。

### 3.3 推理资源

- `ModelRegistry` 支持 `ORT_PROVIDERS`（默认 `CUDAExecutionProvider,CPUExecutionProvider`），
  装了 GPU 版 onnxruntime 自动用 CUDA，否则回退 CPU，无需改代码。
- `ORT_INTRA_THREADS=0` 时按 `CPU 核数 / FACE_WORKERS` 均分，上限 4，避免多 worker 争抢核心
  （FACE_WORKERS 提到 8 后，单会话独占全部核心反而更慢）。
- 转头挑战的奇数帧先算 `yaw_proxy`，只有当偏航比当前最正脸更接近基线时才补算 ArcFace，
  判定仍以落库的正脸帧为准，动作计数口径不变。

## 4. 多实例广播与离线镜像

### 4.1 为什么必须改

`LiveBroadcaster`（签到流水）与 `AdminChangeBroadcaster`（管理端变更）此前只在 JVM 内存内分发：
多副本部署时，写请求落在 A 实例，只有 A 的在线连接收到推送，B/C 的用户要等下次手动刷新。
配置失效同理，跨实例不生效。

### 4.2 实现

- 新增 `RedisPubSubConfig` / `RedisTopicListener`，三类频道：`fa:live:*`、`fa:admin:*`、`fa:sys:config`。
- 无 Redis（`spring.data.redis` 未配）或发布异常时**自动退回本机投递**，单机部署行为不变。
- 事件体仍只含 `{type, scope, serverTime}`，不携带数据本体，权限仍由 GET 的 DataScope 把关。

### 4.3 geo-mcp 镜像

原 `docker-compose` 用 `node:24-alpine` 启动时 `npx -y supergateway` 拉包，首次启动依赖外网且版本漂移。
改为 `deploy/docker/geo-mcp.Dockerfile` 构建期按 npmmirror 预装 `supergateway@4.4.0` + `osm-mcp@0.3.2`，
镜像 `fa/geo-mcp:1.0.0`，离线可起。

## 5. 可观测性与生产安全

| 能力 | 落点 |
| --- | --- |
| Prometheus 抓取 | `/actuator/prometheus`，零外部依赖的 `PrometheusEndpoint`，导出 Micrometer 计数器 + `fa_checkin_commit_total{status}` |
| 人脸指标 | `/internal/metrics`（内网 + 内部令牌）：`fa_face_frame_duration_seconds`、`fa_face_finish_total`、`fa_face_gate_rejects_total{gate}`、`fa_face_vector_sync_total{outcome}`、索引规模 gauge |
| 健康检查修复 | `/face-api/health` 的 `studentCount` / `lastRefreshAt` 此前恒为 0 / null，现反映实际索引状态 |
| 生产密钥门禁 | `ProductionSecurityGuard`：`STRICT_PROD_SECRETS=true` 时若 JWT 密钥、`INTERNAL_TOKEN`、Admin 初始口令为默认值/占位符，**拒绝启动**（fail-closed） |
| 部署前检查 | `deploy/scripts/check-prod-secrets.sh` 静态检查 `.env` |

`STRICT_PROD_SECRETS` 默认 `false`，不改变现有部署；由业主在生产 `.env` 显式开启。

## 6. 契约与配置变更

`contracts/openapi/internal.yaml`：

- 新增 `GET /internal/sessions/{id}/expected-ids`（会话应到学生 ID 快照）。
- `GET /internal/face/vectors` 增加 `If-None-Match` 请求头、`ETag` 响应头、`304` 响应与 `thresholds` 字段。

`deploy/.env.example` 新增三项：

| 变量 | 默认 | 作用 |
| --- | --- | --- |
| `STRICT_PROD_SECRETS` | `false` | 生产密钥门禁开关 |
| `ORT_PROVIDERS` | `CUDAExecutionProvider,CPUExecutionProvider` | ONNX 执行器优先级 |
| `ORT_INTRA_THREADS` | `0` | 单会话线程数，0 = 按核数/worker 均分（上限 4） |

**无数据库迁移**：阈值沿用 `sys_config` 既有键，向量与名单沿用既有表。

## 7. 验证

| 项 | 结果 |
| --- | --- |
| `mvn -o test-compile`（JDK 17） | 通过 |
| 新增后端单测 | `SysConfigReaderTest`、`InternalVectorControllerTest`（ETag 命中/未命中、指纹变化）、`LiveBroadcasterTest`、`ObservabilityAndSecurityTest` |
| `face-service-python` pytest 全量 | 通过（含新增 `test_optimizations.py`：reduceat 聚合与 `candidate_ids` 边界） |
| `admin-web` / `mobile-web` 构建 | 通过（含 `vue-tsc` 类型检查） |
| IT / e2e | 未本机全量执行 |

## 8. 风险与回滚

| 风险 | 处置 |
| --- | --- |
| ETag 指纹基于行级聚合，若「同 id 原地改向量且行数不变」则指纹不变 | 向量变更走删旧插新（现网即如此），软删除会改变 `COUNT`；`InternalVectorControllerTest` 覆盖指纹变化分支 |
| 候选集名单缺失导致漏检 | 仅当 Java 端点可用时启用；异常一律退回全库。名单本身来自 `session_expected`，与实际应到口径一致 |
| Redis 成为新依赖 | 未配置或异常时自动本机投递，单机部署零影响 |
| 线程均分反而降吞吐 | `ORT_INTRA_THREADS` 可显式覆盖；默认上限 4，不影响单 worker 部署 |
| 严格密钥门禁误伤 | 默认关闭；仅在显式开启时生效，报错信息列出具体违规项 |

回滚：`STRICT_PROD_SECRETS=false`、清空 `ORT_*`、移除 Redis 配置即回到上一形态；
`candidate_ids` 与 `304` 均为兼容性增补，Java/Python 任意一侧回滚都不会破坏链路。

## 9. 遗留

- 本轮同批还包含 admin-web / mobile-web 的体验重构（组件拆分、全局待办、跨标签页身份同步、
  「我的记录」页、进行中会话守卫），未单独立 CR，随本版本一并交付。
- e2e 全量仍受 CR-028 遗留缺口阻塞（`flows.enroll_face` 未接同意书步骤，学生采集即 FA-4010），
  与本 CR 无关，恢复前不以此判断本版本质量。
