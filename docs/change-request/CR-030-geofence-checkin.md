# CR-030 签到地理围栏与定位 MCP 接入

- 状态：已实现（待业主验收）
- 影响面：`db`、`backend-java/fa-checkin`、`backend-java/fa-agent`、`admin-web`、`mobile-web`、`agent-service`、`deploy`
- 迁移：`V11__checkin_location.sql`

## 1. 需求与结论

需求三条：找开源免费的定位 MCP；接入前后台；学生签到位置必须与教师在同一范围；大模型可调用该 MCP 得知当前位置。

结论先行：

| 问题 | 结论 |
| --- | --- |
| 用哪个 MCP | **osm-mcp**（MIT，Node，npm 已发布，无需 API Key，自带速率限制与缓存） |
| 定位数据从哪来 | **浏览器 Geolocation API**（学生端/教师端各自采集），不是 MCP |
| 围栏判定放哪 | **Java 本地 Haversine**，不依赖任何在线服务，避免限流/断网误杀整班 |
| MCP 承担什么 | 逆地理编码、地址转坐标、距离换算；供大模型解释「在哪、多远」 |
| 当前设备位置怎么给模型 | 会话锚点随 `get_session_summary` 下发；学生端坐标在签到链路内闭环，不下发给模型 |

## 2. 必须先说清的三件事

### 2.1 MCP 不能自己拿到手机 GPS

MCP 是「把工具暴露给模型」的协议，运行在服务端。它没有权限、也没有通道读取学生手机的位置。
真正的位置只能来自客户端：浏览器 `navigator.geolocation`（WGS84），或微信 JS-SDK / 高德 SDK（GCJ-02）。

因此「让大模型调用 MCP 得知当前位置」的准确含义是：**客户端把坐标交给服务端，模型再通过 MCP 把坐标翻译成地址、或与签到点算距离**。
只靠 IP 定位只能到城市级（数百米到数公里），不能用于签到放行。

### 2.2 坐标系混用是这个功能最大的坑

| 来源 | 坐标系 | 与 WGS84 的偏差 |
| --- | --- | --- |
| 浏览器 Geolocation、GPS 原始 | WGS84 | 0 |
| 高德 / 腾讯地图 SDK、微信 `wx.getLocation` | GCJ-02 | 300~700 m |
| 百度地图 | BD-09 | 更大，且需两步转换 |

半径 200 m 的场景下，坐标系错了等于围栏失效。约定：**客户端声明 `coordSystem`，服务端统一归一到 WGS84 再入库**，`GeoMath.toWgs84` 用迭代反解（残差厘米级）。`anchor_coord_system` / `coord_system` 只留痕，不参与判定。

### 2.3 室内定位精度决定半径不能太小

室外 GPS 5~15 m，城市峡谷 30~50 m，教学楼内经常 100 m 以上或直接无解。
所以默认半径 **200 m**、精度门槛 **100 m**：精度差于 100 m 时既不放行也不判出界，直接让学生换位置重试（FA-3012）。
半径可在 20~1000 m 间按场次调整，但不建议小于 100 m —— 会把在教室后排的学生判出界。

### 2.4 位置是弱证据，不是身份认证

浏览器定位可被开发者工具、模拟定位 App 伪造。本功能只做两件事：提高「人不在现场」的成本、留下可追溯的审计线索。
**不得**以位置作为处分学生的唯一依据；身份判定仍以刷脸三道门禁为准。

## 3. 架构

```
                    ┌──────────────────────────────┐
  教师 admin-web ──▶│ POST /admin/sessions         │  锚点(lat,lng,accuracy)
                    │  locationRequired 默认 true  │
                    └──────────────┬───────────────┘
                                   ▼
                    ┌──────────────────────────────┐
  学生 mobile-web ─▶│ POST /mobile/sessions/{id}/  │  先判位置，再发票
   Geolocation      │      join  { location }      │  超范围 → FA-3011
                    └──────────────┬───────────────┘
                                   ▼
                    ┌──────────────────────────────┐
                    │ LocationGate                 │
                    │  GCJ02→WGS84 → 精度门槛      │
                    │  → Haversine ≤ radius_m      │
                    │  → checkin_location 审计行    │
                    └──────────────┬───────────────┘
                                   │ 票据
                                   ▼
                          刷脸三道门禁（不变）

  大模型 agent-service ── geo_* 白名单 ──▶ geo-mcp (mcp-geocoder)
                                            │
                                            └─ Nominatim / OSM（免费、无 Key）
```

## 4. 为什么 Gate 不调用 MCP

签到是主链路：一场 60 人、每人一次 join。把判定交给第三方会引入三种不可控故障：
Nominatim 限流（1 req/s，突发即 429）、网络抖动、以及「服务不可用时该放行还是全拒」的两难。

Haversine 是 12 行纯函数，Java 本地算，微秒级、零依赖、结果确定。
MCP 只做锦上添花：把坐标说成「教学楼 A」、算两点距离给模型解释。它挂了，签到照常。

## 5. 数据模型

### 5.1 `checkin_session` 新增

| 列 | 说明 |
| --- | --- |
| `anchor_lat/lng` | 教师发起时的位置（WGS84），围栏圆心 |
| `anchor_accuracy_m` | 教师端自报精度，仅留痕 |
| `anchor_coord_system` | 原始坐标系留痕 |
| `anchor_at` | 采集时间 |
| `radius_m` | 半径，默认 200 |
| `location_required` | 默认 1；0 表示只记录不拦截 |

### 5.2 新表 `checkin_location`

一个会话一人一行（`uk_cl_session_student`），记录学生最后一次成功换票的位置、精度、到圆心的距离。
不写进 `attendance`：导出固定 8 列是业主口径，位置属于审计数据，不能污染导出。

## 6. 接口变更

| 接口 | 变更 |
| --- | --- |
| `POST /api/v1/admin/sessions` | 新增 `location`、`radiusM`、`locationRequired`（默认 true） |
| `POST /api/v1/mobile/sessions/{sid}/join` | 新增可选请求体 `{ location }`；判定在发票前 |
| `GET /api/v1/admin/sessions*` | Session 响应新增 `anchorLat/anchorLng/radiusM/locationRequired` |
| `GET /api/v1/mobile/sessions/active` | 不变（不向学生暴露锚点） |
| `POST /api/v1/agent/session` | 新增可选请求体 `{ location }`，随 code 暂存、换票时交回 Agent（不进 URL） |
| `POST /internal/agent/sso/exchange` | 响应新增 `location`（未提供时为 null） |

契约同步：`contracts/openapi/java-api.yaml` 新增 `LocationReq` 与 `AgentSessionReq`，修改
`SessionCreateReq`/`Session`/join 与 Agent 发码端点。

## 7. 错误码

| 码 | HTTP | 文案 | 触发 |
| --- | --- | --- | --- |
| `FA-3010` | 400 | 无法获取你的位置，请允许定位权限后重试 | 必填但未带坐标；教师发起时无锚点 |
| `FA-3011` | 403 | 不在签到范围内，请靠近教室后重试 | 距离 > `radius_m` |
| `FA-3012` | 400 | 定位精度不足，请移动到信号较好的位置重试 | `accuracyM` > 100 |

四处同步已做：`error-codes.json`、`ErrorCode.java`、两份 `errors.ts`。文案与枚举逐字一致。

## 8. 大模型如何用

Java 侧：`get_session_summary` 增加返回 `locationRequired / radiusM / anchorLat / anchorLng`。

Agent 侧（`agent-service/app/tools/geo_mcp.py`）：硬编码白名单三个工具，模型只能看到这些：

| 逻辑名 | MCP 工具 | 用途 |
| --- | --- | --- |
| `geo_reverse_geocode` | `reverse_geocode` | 坐标 → 中文地址 |
| `geo_geocode_address` | `geocode` | 地址 → 坐标 |
| `geo_distance` | `calculate_distance` | 两点直线距离（米） |

设计约束：

1. **不进 Java catalog**：MCP 是公开只读数据，不涉及学生信息；若放进 catalog，Java 要重新实现一遍 MCP 传输层，收益为零。
2. **白名单不可配置**：服务端升级新增工具，模型也调不到。
3. **默认关闭**：`GEO_MCP_URL` 为空时三个工具不出现在 prompt 里，主链路零影响。
4. **失败不改写答案**：MCP 超时返回 `FA-9002`，模型可继续用已有数据回答。

示例问法：
- 「这次签到在哪个楼？」→ `get_session_summary` 拿锚点 → `geo_reverse_geocode`
- 「我在 39.9042,116.4074，离签到点多远？」→ 两点 → `geo_distance`

### 8.1 助手发起的签到也校验位置

Streamlit 是服务端渲染，自己拿不到 GPS。定位由管理端在发码**之前**采集，
放进 `POST /api/v1/agent/session` 的请求体；服务端把它和 code 一起暂存 60 秒，
换票时交回 Agent。**坐标不进 URL**——理由和「JWT 不进 URL」一样：nginx 的
access_log 会原样记录 query string。

```
admin-web ── getCurrentPosition() ──▶ POST /agent/session { location }
                                              │  code 载荷（Redis，60s）
                        agent-service ◀── exchange ──┘  取回 token + location
                                            │
                            session_state["location"]（WGS84）
                                            │ 每轮 ask(location=…)
                            common.apply_location() 注入 anchorLat/anchorLng
                                            │
                            create_session（locationRequired 恒为 true）
```

三条确定性规则，均不依赖模型自觉：

1. **只认浏览器那一份**：`apply_location` 先清空模型可能填写的 `anchor*`，再写入
   `session_state["location"]`。模型既看不到真实定位，也无法指定围栏圆心。
2. **缺失即拒绝**：没有定位就不注入锚点，`create_session` 在**预览阶段**返回
   `FA-3010`，确认卡根本不会出现；不会把请求降级成 `locationRequired=false`。
3. **确认不改写**：锚点在预览时定稿，commit 路径只补不覆盖——否则 paramsHash 变化，
   确认必然 `FA-6003`。定位在确认期间过期不影响本次执行。

定位有效期 `GEO_MAX_AGE_SEC`（默认 1800 秒）。过期后不再注入，助手会提示回管理端
重新打开（重新连接会重新采集）。侧栏常显定位状态，老师不必等学生报错才知道没有圆心。

## 9. 部署

`deploy/docker-compose.yml` 新增 `geo-mcp`（仅内网，不暴露端口）：

```yaml
geo-mcp:
  build:
    context: ..
    dockerfile: deploy/docker/geo-mcp.Dockerfile
    args:
      REGISTRY: ${DOCKER_REGISTRY:-docker.io}
  image: fa/geo-mcp:1.0.0
  environment:
    OSM_ALLOW_TOOLS: geocode,reverse_geocode,straight_line_distance
    OSM_USER_AGENT: gg-attendance/1.0 (+https://github.com/gg-attendance)
```

`deploy/docker/geo-mcp.Dockerfile` 在构建期按 `NPM_REGISTRY`（默认 npmmirror）预装
`supergateway@4.4.0` 与 `osm-mcp@0.3.2`，容器启动不再 `npx -y` 现拉包——避免运行期
依赖公网 npm 与隐式版本漂移，同时规避国内拉取 `node:24-alpine` 基础镜像的 EOF/重置。

Agent 注入 `GEO_MCP_URL=http://geo-mcp:8811/mcp`；`GEO_MAX_AGE_SEC`（默认 1800 秒）
控制教师定位在助手里的有效期，过期后发起签到会被拒绝。

外部 MCP 客户端（Claude Desktop / WorkBuddy / Cursor）可直接接本地 stdio：

```json
{
  "mcpServers": {
    "osm": {
      "command": "npx",
      "args": ["-y", "osm-mcp"],
      "env": {
        "OSM_ALLOW_TOOLS": "geocode,reverse_geocode,straight_line_distance"
      }
    }
  }
}
```

## 10. 备选 MCP 对比

| 项目 | 许可 | Key | 工具 | 适用 |
| --- | --- | --- | --- | --- |
| **osm-mcp** | MIT | 不需要 | 11 个，可按 `OSM_ALLOW_TOOLS` 裁剪；本次只开 3 个 | 本项目：npm 已发布、限流与缓存内建 |
| mcp-geocoder | Apache-2.0 | 不需要 | 5 个（含距离） | 代码简单，但 **npm 未发布**，`npx` 装不上，需自建镜像 |
| mcp-ip-geolocator | MIT | 不需要 | IP 定位（ip-api 45 次/分） | 只能城市级，作降级/风控参考，不能用于放行 |

## 11. 验收清单

1. 教师端：发起签到 → 允许定位 → 显示坐标与精度；关闭位置校验时能正常发起。
2. 学生端：教室内签到成功；到楼外 300 m 触发 FA-3011；拒绝定位且本场必填触发 FA-3010。
3. 坐标系：用高德坐标（GCJ-02）调用 join，服务端归一后距离与真实值相差 < 20 m。
4. 审计：`checkin_location` 每个会话每人一行，重复领票更新时间不新增行。
5. Agent：配置 `GEO_MCP_URL` 后问「签到点在哪」，能返回地址；停掉 geo-mcp 后签到不受影响。
6. 助手发起：允许定位后由助手发起签到 → 场次带锚点且 `locationRequired=1`；
   拒绝定位 → 助手的预览阶段返回 FA-3010，库里不产生场次。
7. 回滚：`location_required=0` 即退化为「只记录不拦截」，无需回滚代码。

## 12. 已知限制

- 助手定位在打开页面时采集，默认 30 分钟有效。教师长时间停留后再发起，
  需回管理端点「重新连接」刷新定位；侧栏会显示采集时间与过期状态。
- 教师端台式机无 GPS 时定位可能失败，需用手机浏览器；助手会拒绝发起，
  确需不校验时改用「发起签到」页的显式开关。
- 位置可伪造；本功能不承诺防作弊，只提高成本并留痕。
- 公共 Nominatim 有 1 req/s 限制与使用政策；校内规模可用，全校级地址预计算需自建。
