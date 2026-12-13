# Event Schema
> schema_version: v2
> 文档状态：current / 已实施
> 生效日期：2026-04-01（v1.0 增量已合入：ADVISORY / ENVIRONMENT_UPDATE / AGENT_STEP / CAPABILITY / LLM_PROVIDER_SELECTION）
> 最后更新：2026-10-26（v1.3 step-1，risk SSE 新增 `NOTICE_ALERT` 航标通告提醒事件）
> 变更摘要：risk 改为 SSE，chat 保持 WebSocket，解释流并入 SSE 风险通道；CHAT 上行支持最后一轮非破坏式重答；v1.0 期间扩展 advisory pipeline、environment 事件拆分、agent step 可见性与 LLM provider 运行时切换；v1.1 增补 historical_case evidence 来源约束；v1.2 增补 learned 轨迹预测的 `prediction_type="gru"` 标识。

## 变更记录
| 版本 | 日期 | 摘要 |
|------|------|------|
| v1 | 2026-03-04 | risk/chat 复用单 WebSocket，speech 作为 chat 子类型 |
| v1 archived | 2026-04-01 | v1 停止生效，归档至 `docs/history/v0.5-mvp/event-schema/SCHEMA_V1.md` |
| v2-draft | 2026-04-01 | 确认 risk/chat 拆连接，定义 SSE + WebSocket 双协议结构 |
| v2 | 2026-04-01 | 协议已落地，文档按当前实现修订 |
| v2 | 2026-04-08 | CHAT/SPEECH payload 新增可选字段 `selected_target_ids`，用于选中目标定向注入 |
| v2 | 2026-04-16 | CHAT payload 新增 `edit_last_user_message`；`selected_target_ids` 语义扩展为可注入最近有效解释文本 |
| v2 | 2026-04-18 | `RISK_UPDATE.environment_context` 新增 `weather` 字段；`active_alerts` 增补天气告警枚举 |
| v2 | 2026-04-24 | risk SSE 新增 `ADVISORY` 事件；新增错误码 `ADVISORY_SCHEMA_FAILED` |
| v2 | 2026-04-25 | CHAT payload 新增 `agent_mode`；WebSocket 连接建立时下发 `CAPABILITY` 握手消息；chat agent path 新增 `AGENT_STEP` 下行事件 |
| v2 | 2026-04-27 | `CAPABILITY` 扩展 LLM provider 能力声明；新增 `SET_LLM_PROVIDER_SELECTION` / `LLM_PROVIDER_SELECTION` 运行时 provider 选择协议 |
| v2 | 2026-04-28 | risk SSE 新增 `ENVIRONMENT_UPDATE`；`RISK_UPDATE` 移除 `environment_context` 并新增 `environment_state_version` |
| v2 | 2026-05-26 | 增补 WebSocket `CLEAR_EXPIRED_EXPLANATIONS` / `EXPIRED_EXPLANATIONS_CLEARED` 与 `selected_explanation_refs` 字段 |
| v2 | 2026-07-01 | `ADVISORY.evidence_items` 增补 `[source: historical_case]` 来源约束：历史相似案例事实必须引用 `query_historical_case_graph` 成功 tool result 中返回的 `case_id` |
| v2 | 2026-07-11 | `target.predicted_trajectory.prediction_type` 增补枚举值 `"gru"`：learned 轨迹预测启用且本帧由 GRU sidecar 生成时标识生成器；默认、禁用与降级路径仍为 `"cv"`，字段结构不变 |
| v2 | 2026-10-26 | risk SSE 新增 `NOTICE_ALERT`：本船计划航线前瞻窗口经过有效航标缓冲范围时的确定性提醒，附通告来源与原文依据 |
| v2 | 2026-11-23 | `ADVISORY` 新增发布前本船 COG 一致性校验与错误码 `ADVISORY_COG_MISMATCH`；Agent loop 超过最大迭代次数改用独立错误码 `ADVISORY_MAX_ITERATIONS_EXCEEDED` |
| v2 | 2026-12-09 | `ADVISORY.status` 增补 `WITHDRAWN`（相关目标风险解除后撤回当前建议）；`ADVISORY.provider` 增补 `fallback`（Agent 生成失败后的规则备用提示）；新增到期续发。不新增错误码，字段结构不变（ADR-018） |

## 1. 文档定位

本文档定义当前已实施并生效的 v2 协议。

- 当前生效协议即本文档
- 本文档用于前后端实现、联调与后续变更控制
- v2 仅重构实时事件协议
- `/api/s57/*` HTTP 海图接口暂不纳入本次 v2 变更范围

## 2. 总体设计

### 2.1 连接拆分

| 连接 | 路径 | 协议 | 方向 |
|---|---|---|---|
| risk | `/api/v2/risk` | SSE | 单向下行 |
| chat | `/api/v2/chat` | WebSocket | 双向 |

### 2.2 设计目标

- risk 流专注实时态势，并承载异步风险解释事件
- explanation 流与 chat 会话解耦，但归属 risk SSE 通道
- speech 不再复用 `CHAT + input_type`，而是独立 `SPEECH` 消息类型
- risk 使用 SSE 原生 envelope，利用浏览器自动重连能力
- chat 保持 WebSocket，承载用户问答与语音交互

## 3. 关键语义约定

### 3.1 `sequence_id`

#### risk 连接

- 不放在 JSON payload 中
- 由 SSE 原生 `id:` 字段承担
- 语义为服务端生成的递增事件序号
- 浏览器断线重连时通过 `Last-Event-ID` 自动带回

#### chat 连接

- 仅存在于 server -> client 的 WebSocket 顶层 envelope
- 语义为服务端在单条 chat 连接内生成的递增事件序号
- 主要用于 Message Deduplication、Idempotency 与 Distributed Tracing
- 不用于传输层重排序控制；WebSocket 基于 TCP，天然保证有序
- 不承担业务会话标识

### 3.2 `conversation_id`

- 仅存在于 chat 业务 payload
- 由客户端生成
- 用于将用户消息、语音转写、LLM 回复绑定到同一问答会话
- 不用于 `EXPLANATION`

### 3.3 `EXPLANATION`

- `EXPLANATION` 不属于 chat 会话消息
- 它是风险触发后由服务端异步产生的解释事件
- 它通过 risk SSE 通道下发
- 前端收到后应展示为风险卡片/解释卡片
- 当前阶段它不携带 `conversation_id`

### 3.4 SSE 重连语义

- risk SSE 断线重连后，只补发最新环境快照与最新风险快照
- 不保证逐条补历史事件
- `Last-Event-ID` 仅用于帮助服务端识别客户端是否断线重连
- 服务端恢复后按 `ENVIRONMENT_UPDATE`、`RISK_UPDATE` 顺序返回当前最新状态；若某类快照尚不存在，则跳过该类

### 3.5 `event_id`

- 原 `message_id` 在 v2 中统一重命名为 `event_id`
- 所有 server -> client 业务事件都必须有 `event_id`
- client -> server 的请求也保留 `event_id`，用于关联回复

## 4. Risk 连接协议

## 4.1 SSE 封包格式

SSE 原生字段承担 envelope 职责，不再额外包一层统一 JSON：

```text
: keepalive

id: {sequence_id}
event: RISK_UPDATE
data: {"event_id":"server-event-xxx", ...payload}

id: {sequence_id}
event: ENVIRONMENT_UPDATE
data: {"event_id":"server-event-xxx", ...payload}

id: {sequence_id}
event: EXPLANATION
data: {"event_id":"server-event-xxx", ...payload}

id: {sequence_id}
event: ERROR
data: {"event_id":"server-event-xxx", ...payload}
```

字段约定：

| SSE 字段 | 语义 |
|---|---|
| `id` | `sequence_id`，服务端递增事件序号 |
| `event` | 事件类型 |
| `data` | payload JSON |
| `: keepalive` | 心跳注释，无业务语义 |

### 4.2 risk 连接事件类型

| event | 说明 |
|---|---|
| `RISK_UPDATE` | 风险快照事件 |
| `ENVIRONMENT_UPDATE` | 环境状态快照事件 |
| `EXPLANATION` | 风险解释事件 |
| `ADVISORY` | 场景级 AI 航行建议事件 |
| `NOTICE_ALERT` | 计划航线航标通告提醒事件（确定性计算，不经 LLM） |
| `ERROR` | risk 连接错误事件 |

### 4.3 `RISK_UPDATE` payload

```json
{
  "event_id": "server-event-xxx",
  "risk_object_id": "123456789-2026-04-01T03:21:15Z",
  "timestamp": "2026-04-01T03:21:15Z",
  "environment_state_version": 17,
  "governance": { "mode": "adaptive", "trust_factor": 1.0 },
  "own_ship": {
    "id": "123456789",
    "position": { "lon": 114.3, "lat": 30.5 },
    "dynamics": { "sog": 12.5, "cog": 90.0, "hdg": 90.0, "rot": 0.0 },
    "platform_health": { "status": "NORMAL", "description": "" },
    "future_trajectory": { "prediction_type": "linear" },
    "safety_domain": {
      "shape_type": "ellipse",
      "dimensions": { "fore_nm": 0.5, "aft_nm": 0.1, "port_nm": 0.2, "stbd_nm": 0.2 }
    }
  },
  "targets": [
    {
      "id": "413999001",
      "tracking_status": "tracking",
      "position": { "lon": 114.31, "lat": 30.51 },
      "vector": { "speed_kn": 8.0, "course_deg": 45.0 },
      "predicted_trajectory": {
        "prediction_type": "cv",
        "horizon_seconds": 600,
        "points": [
          { "lat": 30.512, "lon": 114.312, "offset_seconds": 30 },
          { "lat": 30.514, "lon": 114.314, "offset_seconds": 60 }
        ]
      },
      "risk_assessment": {
        "risk_level": "WARNING",
        "cpa_metrics": { "dcpa_nm": 0.42, "tcpa_sec": 180.0 },
        "risk_score": 0.85,
        "risk_confidence": 0.9,
        "risk_determinable": true,
        "graphic_cpa_line": { "own_pos": [114.3, 30.5], "target_pos": [114.31, 30.51] },
        "ozt_sector": { "start_angle_deg": 35.0, "end_angle_deg": 55.0, "is_active": true },
        "encounter_type": "CROSSING"
      }
    }
  ]
}
```

约束：

- `risk_assessment.explanation` 在 v2 中移除
- `all_targets` 不再出现在 risk payload 中
- `simulation_layer` 不再出现在 risk payload 中
- `target.predicted_trajectory` 为可选字段；存在时结构固定为 `{ prediction_type, horizon_seconds, points[] }`
- `target.predicted_trajectory.prediction_type` 标识轨迹生成器：`"cv"`（默认 CV/CTR 外推，含 learned 禁用与降级回退）或 `"gru"`（learned 预测启用且本帧由 GRU sidecar 生成，此时 `horizon_seconds` 扩展至约 460s）；CTR 属 CV 引擎内部升级，不改变 `"cv"` 取值
- `target.risk_assessment.encounter_type` 为可选字段；取值为 `HEAD_ON` / `OVERTAKING` / `CROSSING` / `UNDEFINED`
- `target.risk_assessment.risk_determinable` 为布尔值，默认 `true`。为 `false` 表示本船或目标船航速、航向数据不可用，CPA/TCPA 无法计算，风险无法判断；此时 `risk_level` 仍为 `SAFE`（保持取值集合不变），消费方不得把它当作风险已解除。两船平行同速或均静止属于“没有会聚趋势”，`risk_level` 为 `SAFE` 且 `risk_determinable` 为 `true`。若目标已侵入本船船域，`risk_level` 由船域规则抬高，`risk_determinable` 仍为 `true`
- `environment_state_version` 指向该风险快照引用的最新环境状态版本；前端不得用该字段重建环境内容
- `governance.trust_factor` 表示本船状态置信度；本船置信度缺失或不可解析时取 `0.0`

### 4.4 `ENVIRONMENT_UPDATE` payload

```json
{
  "event_id": "server-event-xxx",
  "timestamp": "2026-04-28T06:00:00Z",
  "environment_state_version": 17,
  "reason": "WEATHER_UPDATED",
  "changed_fields": ["weather", "weather_zones", "active_alerts"],
  "environment_context": {
    "safety_contour_val": 10.0,
    "active_alerts": ["LOW_VISIBILITY", "SHOAL_PROXIMITY"],
    "weather": {
      "weather_code": "FOG",
      "visibility_nm": 0.8,
      "precipitation_mm_per_hr": 0.0,
      "wind": { "speed_kn": 3.2, "direction_from_deg": 225.0 },
      "surface_current": { "speed_kn": 0.4, "set_deg": 90.0 },
      "sea_state": 2,
      "source_zone_id": "fog-bank-east",
      "updated_at": "2026-04-18T10:22:15Z"
    },
    "weather_zones": null,
    "hydrology": {
      "own_ship_min_depth_m": 8.3,
      "nearest_shoal_nm": 0.0,
      "nearest_obstruction": {
        "category": "WRECK",
        "distance_nm": 0.71,
        "bearing_deg": 37
      }
    }
  }
}
```

约束：

- `reason` 取值为 `WEATHER_UPDATED` / `WEATHER_EXPIRED` / `SAFETY_CONTOUR_UPDATED` / `SAFETY_CONTOUR_RESET` / `OWN_SHIP_ENV_REEVALUATED`
- `changed_fields` 仅用于前端优化和调试提示，不作为语义真值；前端收到事件后整体替换环境状态
- `environment_context.weather` 为可选字段；无实时天气源或超过陈旧阈值时取 `null`
- `environment_context.weather_zones` 与 `weather` 联动；当 `weather == null` 时同步取 `null`
- `environment_context.hydrology` 为可选字段；水文查询完全不可用时取 `null`，子字段未知时取 `null`
- `environment_context.active_alerts` 可包含共享环境告警枚举：`LOW_VISIBILITY` / `HIGH_WIND` / `HEAVY_PRECIPITATION` / `STRONG_CURRENT_SET` / `SHOAL_PROXIMITY` / `OBSTRUCTION_NEARBY` / `DEPTH_DATA_MISSING`

### 4.5 `ERROR` payload（risk）

```json
{
  "event_id": "server-event-xxx",
  "connection": "risk",
  "error_code": "string",
  "error_message": "string",
  "reply_to_event_id": null,
  "timestamp": "2026-04-01T03:21:30Z"
}
```

### 4.6 `EXPLANATION` payload（risk）

说明：

- 用于风险解释卡片
- 与 chat 会话解耦
- 通过 risk SSE 通道下发
- 不携带 `conversation_id`

```json
{
  "event_id": "server-event-xxx",
  "risk_object_id": "123456789-2026-04-01T03:21:15Z",
  "target_id": "413999001",
  "risk_level": "WARNING",
  "provider": "gemini",
  "text": "目标船正接近本船，建议保持关注。",
  "timestamp": "2026-04-01T03:21:18Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端事件 ID |
| `risk_object_id` | `string` | 对应的风险快照帧 ID |
| `target_id` | `string` | 被解释目标 ID |
| `risk_level` | `string` | 解释对应的风险等级 |
| `provider` | `string` | `gemini` / `zhipu` / `fallback` |
| `text` | `string` | 解释文本 |
| `timestamp` | `string` | 解释生成时间 |

### 4.7 `ADVISORY` payload（risk）

说明：

- 用于场景级 AI 航行建议卡片
- 通过 risk SSE 通道下发，独立于 `EXPLANATION`
- 不进入最新快照 replay 缓存，新连接不补发
- 生命周期：前端收到新 advisory 时将旧 active advisory 标记为 `SUPERSEDED` 并归档
- 到期续发（`llm.advisory.renewal-enabled=true`）：当前建议到期前 `renewal-lead-seconds`，若相关会遇仍处于危险状态，后端重新生成建议，新建议以 `supersedes_id` 顶替旧建议
- 撤回（`llm.advisory.renewal-enabled=true`）：当前建议的 `affected_targets` 全部不再处于未结束会遇（危险解除满 `encounter-clear-seconds` 或目标消失）且建议未过期时，后端发送一条 `status="WITHDRAWN"` 的 `ADVISORY`：`advisory_id` 为被撤回建议的 ID，`supersedes_id` 为 `null`，`valid_until` 等于 `timestamp`，`affected_targets`、`provider`、`snapshot_version`、`risk_level` 沿用被撤回建议，`summary` 以“建议已撤回”开头，`recommended_action.type="MONITOR"`、`urgency="LOW"`，`evidence_items` 为空数组。前端收到后，若其 ID 等于当前 active advisory，则将其以 `WITHDRAWN` 归档并清空 active；否则忽略。撤回后下一条建议的 `supersedes_id` 为 `null`
- 规则备用提示（`llm.advisory.fallback-enabled=true`）：Agent 生成失败（见下方错误码，以及 `LLM_*` 提供商失败、工具失败、执行器拒绝任务）时，先照常发送 `ERROR`，再发送一条 `provider="fallback"` 的 `ACTIVE` advisory。内容只取触发快照中的风险事实与避碰规则条款，不含经工具评估的机动数值；`summary` 以“规则备用提示”开头，`evidence_items` 每个危险目标一条 `[source: risk_snapshot]`，末条为 `[source: rule_fallback]` 并写明触发失败的错误码；`valid_until` 为 `timestamp` 加 `fallback-valid-seconds`。快照中无危险目标时不发送。快照版本滞后丢弃的路径不发送

```json
{
  "event_id": "server-event-xxx",
  "advisory_id": "advisory-uuid",
  "risk_object_id": "snapshot-12345",
  "snapshot_version": 12345,
  "scope": "SCENE",
  "status": "ACTIVE",
  "supersedes_id": null,
  "valid_until": "2026-04-24T10:25:00Z",
  "risk_level": "ALARM",
  "provider": "gemini",
  "timestamp": "2026-04-24T10:23:00Z",
  "summary": "目标 413999001 进入紧急接近态势，建议立即采取避让动作。",
  "affected_targets": ["413999001"],
  "recommended_action": {
    "type": "COURSE_CHANGE",
    "description": "建议右转并持续监控 TCPA 变化。",
    "urgency": "IMMEDIATE"
  },
  "evidence_items": [
    "目标 413999001 DCPA 0.12 nm，低于 WARNING 阈值 0.5 nm。",
    "目标 413999001 TCPA 138 s，低于 300 s 紧急阈值。"
  ]
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端事件 ID |
| `advisory_id` | `string` | 本条 advisory 的唯一 ID（UUID） |
| `risk_object_id` | `string` | 关联的风险快照帧 ID |
| `snapshot_version` | `number` | 触发此 advisory 的快照版本号 |
| `scope` | `string` | 固定为 `SCENE` |
| `status` | `string` | `ACTIVE` / `SUPERSEDED` / `WITHDRAWN`；后端只发送 `ACTIVE` 与 `WITHDRAWN`，`SUPERSEDED` 由前端归档时标记 |
| `supersedes_id` | `string\|null` | 被本条取代的上一条 advisory ID |
| `valid_until` | `string` | advisory 前端展示有效期（ISO 8601） |
| `risk_level` | `string` | 场景最高风险等级，由后端从快照填充 |
| `provider` | `string` | LLM 提供商标识；`fallback` 表示规则备用提示 |
| `timestamp` | `string` | advisory 生成时间 |
| `summary` | `string` | 场景级综合建议摘要 |
| `affected_targets` | `string[]` | 涉及目标 ID 列表 |
| `recommended_action.type` | `string` | 动作类型枚举 |
| `recommended_action.description` | `string` | 动作描述 |
| `recommended_action.urgency` | `string` | 紧急程度枚举 |
| `evidence_items` | `string[]` | 支撑建议的数值/状态事实列表（来自工具结果）；水深、浅区或障碍物事实必须包含 `[source: hydrology]`，且来源为 `query_bathymetry` 或 `evaluate_maneuver_hydrology` tool result；历史相似案例事实必须包含 `[source: historical_case]` 与所引用案例的 `case_id`，且来源为 `query_historical_case_graph` 的成功 tool result |

新增错误码：

- `ADVISORY_SCHEMA_FAILED`：advisory 输出解析校验失败（含 JSON/schema 字段缺失、目标 ID 未知、hydrology 与 historical_case 来源校验失败等）
- `ADVISORY_MAX_ITERATIONS_EXCEEDED`：advisory Agent loop 达到最大迭代次数仍未产出可发布结果。该路径不发送模型生成的 `ADVISORY`（规则备用提示开启时随后发送 `provider="fallback"` 的建议），完成回调释放空覆盖集合，日志保留 `exceeded max iterations` 警告；与解析/来源校验失败的 `ADVISORY_SCHEMA_FAILED` 区分
- `ADVISORY_COG_MISMATCH`：`summary`、`recommended_action.description` 或 `evidence_items` 中声明的本船当前对地航向（COG），与触发快照 `own_ship.cog_deg`（与 `get_own_ship_state` 返回的 `own_ship.cog_deg` 同源）的圆周最短角差严格大于 1°。若存在本船当前航向声明但快照参考 COG 缺失或无效，同样拒发。参考 COG 有效范围为 `[0, 360)`（见 [Simulator MQTT 消息格式 §4.3](../simulator/SIMULATOR_MESSAGE_FORMAT.md#43-语义约束) 中对 AIS 无效 COG 的约定）；文本中的 `360` 按 `0` 处理，超出范围的声称值直接拒发，不做取模归一。目标船航向、拟转航向、相对转角、方位、船首向/heading 不参与比较；从当前值改为其他航向的机动描述只核对“当前值”。拒发整条建议，不重试、不修正文案、不更新上一条 advisory ID，并记录 `Advisory discarded` 前缀日志（含字段、声称值、参考值，不含完整模型文本）

### 4.8 `NOTICE_ALERT` payload（risk）

说明：

- 本船沿当前计划航线（`GET /api/v2/navigation/route/active`）前瞻 `lookahead_minutes` 内将进入某个状态为 `VALID` 的航标 `buffer_m` 缓冲范围时下发；命中与 ETA 由后端沿航线确定性计算，不经 LLM
- 航标数据来自离线流水线 `notice-pipeline/` 推演的武汉航道局航标通告状态（`GET /api/v2/navigation/notices/aton`）；`data_cutoff` 为快照覆盖的最晚发布日期，之后的变更系统未知
- 生命周期：每个航标每次接近对应一个 `alert_id`。首次进入前瞻窗口发送 `status=ACTIVE`；活动期间以同一 `alert_id` 周期性重发 `ACTIVE` 刷新 ETA（前端按 `alert_id` upsert，不视为新提醒）；驶过缓冲范围、偏离航线或航线更换时发送 `status=CLEARED`
- 不进入最新快照 replay 缓存，新连接不补发；活动提醒在下一次刷新周期重新出现。断线期间可能错过 `CLEARED`，客户端应在连接建立（含重连）或断开时丢弃本地活动提醒，以后续刷新为准

```json
{
  "event_id": "server-event-xxx",
  "alert_id": "notice-alert-uuid",
  "status": "ACTIVE",
  "clear_reason": null,
  "timestamp": "2026-10-26T02:00:00Z",
  "route_id": "wuhan-demo-own",
  "aton": {
    "aton_id": "7a7657243835",
    "name": "武汉二桥#1红浮",
    "waterway": "汉口水道",
    "is_virtual": true,
    "state": "VALID",
    "last_action": "SET",
    "effective_at": "2026-09-24T15:30:00+08:00",
    "lon": 114.3228333,
    "lat": 30.6059167
  },
  "distance_along_route_m": 1240.0,
  "lateral_offset_m": 120.0,
  "eta_seconds": 210,
  "buffer_m": 200.0,
  "lookahead_minutes": 60.0,
  "notice": {
    "notice_id": "t20260924_490370",
    "notice_no": "汉道通〔2026〕210号",
    "title": "长江武汉航道局关于航标优化调整的航道通告",
    "published_at": "2026-09-24",
    "url": "https://www.cjhdj.com.cn/hdfw/hdtg/xy/202609/t20260924_490370.shtml",
    "item_seq": 5
  },
  "evidence": { "action": "设置", "position_raw": "位置：30°36′21″.3N，114°19′22″.2E" },
  "data_cutoff": "2026-10-23"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端事件 ID |
| `alert_id` | `string` | 本次接近的提醒 ID；刷新与清除沿用同一 ID |
| `status` | `string` | `ACTIVE` / `CLEARED` |
| `clear_reason` | `string\|null` | `PASSED`（驶过）/ `OFF_ROUTE`（到有限航段的距离超过航段偏航限）/ `ROUTE_CHANGED`（计划航线更换）；`ACTIVE` 时为 `null` |
| `timestamp` | `string` | 计算时刻（ISO 8601） |
| `route_id` | `string` | 计算所依据的计划航线 ID |
| `aton` | `object` | 航标身份、状态、最后动作、生效时间与 WGS84 位置 |
| `distance_along_route_m` | `number` | 本船沿航线到缓冲范围进入点的距离；`CLEARED` 时为 `0` |
| `lateral_offset_m` | `number` | 航标到计划航线的最短距离 |
| `eta_seconds` | `number\|null` | 预计进入缓冲范围的秒数（沿航线距离 / 当前 SOG）；`CLEARED` 时为 `null` |
| `buffer_m` | `number` | 缓冲半径（后端配置 `navigation.notice-alert.buffer-m`；前端绘制缓冲圈以此为准，不复制阈值） |
| `lookahead_minutes` | `number` | 前瞻时域（后端配置） |
| `notice` | `object\|null` | 决定航标当前状态的通告条目：通告 ID、编号、标题、发布日期、原文 URL、条目序号 |
| `evidence` | `object` | 该条目各字段的原文片段（字段名 → 原文），均已在通告快照中逐字校验 |
| `data_cutoff` | `string\|null` | 通告快照覆盖的最晚发布日期 |

## 5. Chat 连接协议

### 5.1 WebSocket 上行 envelope

```json
{
  "type": "PING | CHAT | SPEECH | CLEAR_HISTORY | SET_LLM_PROVIDER_SELECTION",
  "source": "client",
  "payload": {}
}
```

上行约束：

- 顶层无 `sequence_id`
- 会话锚定由 payload 内 `conversation_id` 承担
- `source` 固定为 `client`

### 5.2 WebSocket 下行 envelope

```json
{
  "type": "PONG | CAPABILITY | LLM_PROVIDER_SELECTION | CHAT_REPLY | AGENT_STEP | SPEECH_TRANSCRIPT | CLEAR_HISTORY_ACK | ERROR",
  "source": "server",
  "sequence_id": "string",
  "payload": {}
}
```

下行约束：

- `sequence_id` 为单条 chat 连接内的服务端递增序号
- `source` 固定为 `server`
- 真正业务数据全部在 `payload`

### 5.3 chat 连接消息类型

#### client -> server

| type | payload |
|---|---|
| `PING` | `null` |
| `CHAT` | `ChatPayload` |
| `SPEECH` | `SpeechPayload` |
| `CLEAR_HISTORY` | `ClearHistoryPayload` |
| `CLEAR_EXPIRED_EXPLANATIONS` | `ClearExpiredExplanationsPayload` |
| `SET_LLM_PROVIDER_SELECTION` | `SetLlmProviderSelectionPayload` |

#### server -> client

| type | payload |
|---|---|
| `PONG` | `null` |
| `CAPABILITY` | `ChatCapabilityPayload` |
| `LLM_PROVIDER_SELECTION` | `LlmProviderSelectionPayload` |
| `CHAT_REPLY` | `ChatReplyPayload` |
| `AGENT_STEP` | `AgentStepPayload` |
| `SPEECH_TRANSCRIPT` | `SpeechTranscriptPayload` |
| `CLEAR_HISTORY_ACK` | `ClearHistoryAckPayload` |
| `EXPIRED_EXPLANATIONS_CLEARED` | `ExpiredExplanationsClearedPayload` |
| `ERROR` | `ErrorPayload` |

## 6. Payload 定义

### 6.1 `CHAT`

```json
{
  "type": "CHAT",
  "source": "client",
  "payload": {
    "conversation_id": "conversation-xxx",
    "event_id": "client-event-xxx",
    "content": "请评估当前风险",
    "agent_mode": "CHAT",
    "selected_target_ids": ["413999001"],
    "selected_explanation_refs": [
      { "target_id": "413999001", "explanation_event_id": "server-event-xxx" }
    ],
    "edit_last_user_message": false
  }
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `conversation_id` | `string` | 客户端会话 ID |
| `event_id` | `string` | 当前用户请求事件 ID |
| `content` | `string` | 用户问题文本 |
| `agent_mode` | `string` | 可选；`CHAT`（默认）走普通 prompt 拼接路径，`AGENT`走 agent loop；缺省视为 `CHAT` |
| `selected_target_ids` | `string[]` | 可选，用户选中的目标船 ID 列表；存在时后端注入选中目标的风险详情；若存在最近有效解释文本且目标当前仍被追踪且非 SAFE，则一并注入；不控制 agent 路由 |
| `selected_explanation_refs` | `object[]` | 可选，引用的解释事件列表；每个对象含 `target_id` 与 `explanation_event_id`；用于显式指定要注入的解释上下文 |
| `edit_last_user_message` | `boolean` | 可选；`true` 表示本次请求用于编辑并重答当前会话最后一组 `USER / ASSISTANT` 轮次 |

补充语义：

- `edit_last_user_message` 不传或为 `false` 时，按普通追加会话处理。
- `edit_last_user_message=true` 时，服务端先基于编辑后的文本生成新回复；仅在生成成功后替换最后一组 `USER / ASSISTANT`，失败时保留旧轮次不破坏会话历史。

### 6.2 `SPEECH`

```json
{
  "type": "SPEECH",
  "source": "client",
  "payload": {
    "conversation_id": "conversation-xxx",
    "event_id": "client-event-xxx",
    "audio_data": "<base64>",
    "audio_format": "webm",
    "mode": "direct",
    "selected_target_ids": ["413999001"]
  }
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `conversation_id` | `string` | 客户端会话 ID |
| `event_id` | `string` | 当前语音请求事件 ID |
| `audio_data` | `string` | Base64 音频内容 |
| `audio_format` | `string` | 音频格式 |
| `mode` | `string` | `direct` / `preview` |
| `selected_target_ids` | `string[]` | 可选，用户选中的目标船 ID 列表；`direct` 模式下透传至 LLM 链路，并沿用 CHAT 的选中目标上下文注入语义 |

约束：

- `audio_data` 非空
- `audio_data` 必须是合法 Base64
- 解码后音频大小不得超过 10MB
- 默认转写语言为 `zh`

### 6.3 `CLEAR_HISTORY`

```json
{
  "type": "CLEAR_HISTORY",
  "source": "client",
  "payload": {
    "conversation_id": "conversation-xxx",
    "event_id": "client-event-xxx"
  }
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `conversation_id` | `string` | 要清理的客户端会话 ID |
| `event_id` | `string` | 当前清理请求事件 ID |

### 6.4 `CHAT_REPLY`

文本问答与 `mode=direct` 语音问答共用同一回复类型：

```json
{
  "event_id": "server-event-xxx",
  "conversation_id": "conversation-xxx",
  "reply_to_event_id": "client-event-xxx",
  "role": "assistant",
  "content": "...",
  "provider": "gemini",
  "timestamp": "2026-04-01T03:21:18Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端回复事件 ID |
| `conversation_id` | `string` | 会话 ID |
| `reply_to_event_id` | `string` | 关联的客户端请求事件 ID |
| `role` | `string` | 固定为 `assistant` |
| `content` | `string` | LLM 回复文本 |
| `provider` | `string` | `gemini` / `zhipu` |
| `timestamp` | `string` | 回复时间 |

### 6.5 `SPEECH_TRANSCRIPT`

```json
{
  "event_id": "server-event-xxx",
  "conversation_id": "conversation-xxx",
  "reply_to_event_id": "client-event-xxx",
  "transcript": "请评估当前风险",
  "language": "zh",
  "timestamp": "2026-04-01T03:21:15Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端转写事件 ID |
| `conversation_id` | `string` | 会话 ID |
| `reply_to_event_id` | `string` | 对应语音请求事件 ID |
| `transcript` | `string` | 转写文本 |
| `language` | `string` | 语种，当前默认 `zh` |
| `timestamp` | `string` | 转写完成时间 |

补充：

- `mode=preview` 时，到 `SPEECH_TRANSCRIPT` 为止，不继续触发 LLM

### 6.6 `CLEAR_HISTORY_ACK`

```json
{
  "event_id": "server-event-xxx",
  "conversation_id": "conversation-xxx",
  "reply_to_event_id": "client-event-xxx",
  "timestamp": "2026-04-09T09:20:00Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端确认事件 ID |
| `conversation_id` | `string` | 已清理的会话 ID |
| `reply_to_event_id` | `string` | 对应的 `CLEAR_HISTORY` 请求事件 ID |
| `timestamp` | `string` | 清理确认时间 |

### 6.7 `CLEAR_EXPIRED_EXPLANATIONS`

```json
{
  "type": "CLEAR_EXPIRED_EXPLANATIONS",
  "source": "client",
  "payload": {
    "event_id": "client-event-xxx"
  }
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 当前请求事件 ID |

### 6.8 `EXPIRED_EXPLANATIONS_CLEARED`

```json
{
  "event_id": "server-event-xxx",
  "reply_to_event_id": "client-event-xxx",
  "removed_event_ids": ["explanation-event-1", "explanation-event-2"],
  "cutoff_time": "2026-05-07T08:00:00Z",
  "timestamp": "2026-05-07T08:00:05Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端事件 ID |
| `reply_to_event_id` | `string` | 对应的客户端请求事件 ID |
| `removed_event_ids` | `string[]` | 已从服务端缓存中移除的解释事件 ID 列表 |
| `cutoff_time` | `string` | 服务端执行本次过期清理的评估时间 |
| `timestamp` | `string` | 服务端完成清理的时间 |

### 6.9 `CAPABILITY`

WebSocket 连接建立后，后端必须发送一次 `CAPABILITY` 消息，告知前端当前服务的能力可用性。前端在收到该消息前，不得发送依赖能力判断的请求。

```json
{
  "event_id": "server-event-xxx",
  "chat_available": true,
  "agent_available": true,
  "speech_transcription_available": true,
  "disabled_reasons": {
    "agent": null,
    "speech_transcription": null
  },
  "llm_providers": [
    {
      "provider": "gemini",
      "display_name": "Gemini",
      "available": true,
      "supported_tasks": ["explanation", "chat", "agent"],
      "degraded_tasks": [],
      "quota_status": "UNKNOWN"
    },
    {
      "provider": "zhipu",
      "display_name": "Zhipu",
      "available": true,
      "supported_tasks": ["explanation", "chat", "agent"],
      "degraded_tasks": ["agent"],
      "quota_status": "UNKNOWN"
    }
  ],
  "effective_provider_selection": {
    "explanation_provider": "zhipu",
    "chat_provider": "gemini"
  },
  "provider_selection_mutable": true,
  "timestamp": "2026-04-25T10:00:00Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端事件 ID |
| `chat_available` | `boolean` | 普通 chat 路径是否可用 |
| `agent_available` | `boolean` | agent loop 路径是否可用（`llm.agent-mode-enabled=true` 且相关组件可用） |
| `speech_transcription_available` | `boolean` | 语音转录路径是否可用 |
| `disabled_reasons` | `object\|null` | 各能力不可用时的原因文本；均可用时可为 `null` 或省略 |
| `llm_providers` | `LlmProviderCapability[]` | 后端声明的 provider 可用性与任务支持矩阵 |
| `effective_provider_selection` | `LlmProviderSelection` | 当前实际生效的任务级 provider 选择 |
| `provider_selection_mutable` | `boolean` | 当前部署是否允许前端运行时切换 provider；本阶段固定为 `true` |
| `timestamp` | `string` | 消息发送时间 |

`LlmProviderCapability` 字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `provider` | `LlmProviderId` | `gemini` 或 `zhipu` |
| `display_name` | `string` | 前端展示名 |
| `available` | `boolean` | provider client 是否已配置并注册 |
| `supported_tasks` | `LlmTaskType[]` | 支持的任务：`explanation` / `chat` / `agent` |
| `degraded_tasks` | `LlmTaskType[]` | 降级支持的任务；如 Zhipu agent path 可返回最终文本但工具能力弱于 Gemini |
| `quota_status` | `LlmQuotaStatus` | 当前为静态占位值 `UNKNOWN` |
| `disabled_reason` | `string\|null` | provider 不可用时的原因 |

`LlmProviderSelection` 字段：

| 字段 | 类型 | 说明 |
|---|---|---|
| `explanation_provider` | `LlmProviderId` | 后续 risk explanation 生成使用的 provider |
| `chat_provider` | `LlmProviderId` | 普通 chat、chat agent、advisory agent 共用的 provider |

前端消费规则：

- 连接建立后（`onopen`）将 capability 状态置为 `pending`，并启动 3000ms 超时计时器
- 收到 `CAPABILITY` 后清除计时器，将状态置为 `ready`，并按字段禁用对应 UI 入口
- 超时仍未收到 `CAPABILITY` 时，将状态置为 `unavailable`，关闭连接触发重连
- 每次重连后必须重复以上流程；旧连接迟到的 `CAPABILITY` 不得覆盖新连接状态
- 同一连接内 provider 选择变更不重复发送 `CAPABILITY`；应通过 `LLM_PROVIDER_SELECTION` ACK 更新前端状态

### 6.10 `SET_LLM_PROVIDER_SELECTION` / `LLM_PROVIDER_SELECTION`

`SET_LLM_PROVIDER_SELECTION` 用于前端提交运行时 provider 选择。字段均可选，但至少必须提供一个；未提供字段保持当前选择不变。

上行：

```json
{
  "event_id": "client-event-xxx",
  "explanation_provider": "gemini",
  "chat_provider": "zhipu"
}
```

下行 ACK：

```json
{
  "event_id": "server-event-xxx",
  "reply_to_event_id": "client-event-xxx",
  "effective_provider_selection": {
    "explanation_provider": "gemini",
    "chat_provider": "zhipu"
  },
  "timestamp": "2026-04-27T10:00:00Z"
}
```

约束：

- provider 不存在、不可用或不支持目标任务时，后端返回 `ERROR`，`error_code = INVALID_CHAT_REQUEST`
- 成功 ACK 后，前端更新本地 effective selection 并清除 pending 状态
- 收到对应 `ERROR` 后，前端恢复提交前的 selection 并展示错误状态
- `CHAT` / `SPEECH` 请求不携带 provider 字段；后端按当前 selection store 路由

### 6.11 `AGENT_STEP`

仅在 `agent_mode = AGENT` 请求处理期间发送，用于实时展示工具调用进度。每完成一个工具调用阶段发送一条。

```json
{
  "event_id": "server-event-xxx",
  "conversation_id": "conversation-xxx",
  "reply_to_event_id": "client-event-xxx",
  "step_id": "step-1",
  "tool_name": "get_risk_snapshot",
  "status": "SUCCEEDED",
  "message": "已读取风险快照",
  "timestamp": "2026-04-25T10:00:01Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端事件 ID |
| `conversation_id` | `string` | 所属会话 ID |
| `reply_to_event_id` | `string` | 对应的客户端请求事件 ID，用于挂到对应 pending 消息下 |
| `step_id` | `string` | 单次请求内唯一的 step 标识 |
| `tool_name` | `string\|null` | 工具名；`FINALIZING` 等非工具阶段可为 `null` |
| `status` | `string` | `RUNNING` / `SUCCEEDED` / `FAILED` / `FINALIZING` |
| `message` | `string` | 前端展示文案，如"正在读取风险快照"、"工具调用完成" |
| `timestamp` | `string` | 服务端生成时间 |

发送规则：

- 决定调用工具前发送 `RUNNING`；工具返回后发送 `SUCCEEDED`；工具失败发送 `FAILED`
- 所有工具轮次完成并准备最终回复时，发送一次 `FINALIZING`
- 若 provider 首轮直接返回文本且无工具调用，允许只发送 `FINALIZING`
- 失败路径（provider failure、max iterations exceeded）不发送 `FINALIZING`；前端收到 `ERROR` 时应将最后一个 `RUNNING` step 标记为 `FAILED`

### 6.12 `ERROR`

SSE 与 WebSocket chat 下行共用：

```json
{
  "event_id": "server-event-xxx",
  "connection": "chat",
  "error_code": "LLM_TIMEOUT",
  "error_message": "human-readable description",
  "reply_to_event_id": "client-event-xxx",
  "timestamp": "2026-04-01T03:21:30Z"
}
```

字段说明：

| 字段 | 类型 | 说明 |
|---|---|---|
| `event_id` | `string` | 服务端错误事件 ID |
| `connection` | `string` | `risk` / `chat` |
| `error_code` | `string` | 错误码 |
| `error_message` | `string` | 可读错误描述 |
| `reply_to_event_id` | `string|null` | 关联请求事件 ID；risk 中为 `null` |
| `timestamp` | `string` | 错误时间 |

当前错误码枚举：

- `INVALID_CHAT_REQUEST`
- `INVALID_SPEECH_REQUEST`
- `TRANSCRIPTION_FAILED`
- `TRANSCRIPTION_TIMEOUT`
- `INVALID_AUDIO_FORMAT`
- `AUDIO_TOO_LARGE`
- `LLM_TIMEOUT`
- `LLM_REQUEST_FAILED`
- `LLM_DISABLED`
- `CONVERSATION_BUSY`

### 6.13 `PING / PONG`

```json
{ "type": "PING", "source": "client", "payload": null }
{ "type": "PONG", "source": "server", "sequence_id": "xxx", "payload": null }
```

## 7. 枚举汇总

| 枚举 | 值 |
|---|---|
| RiskLevel | `SAFE` / `CAUTION` / `WARNING` / `ALARM` |
| SpeechMode | `direct` / `preview` |
| Connection | `risk` / `chat` |
| TrackingStatus | `tracking` / `stale` |
| PredictionType | `linear` / `cv` |
| EncounterType | `HEAD_ON` / `OVERTAKING` / `CROSSING` / `UNDEFINED` |
| SafetyDomainShape | `ellipse` |
| RiskSseEventType | `RISK_UPDATE` / `ENVIRONMENT_UPDATE` / `EXPLANATION` / `ADVISORY` / `NOTICE_ALERT` / `ERROR` |
| NoticeAlertStatus | `ACTIVE` / `CLEARED` |
| NoticeAlertClearReason | `PASSED` / `OFF_ROUTE` / `ROUTE_CHANGED` |
| AtonState | `VALID` / `POSITION_UNVERIFIED` / `MALFUNCTION` / `REMOVED` |
| AdvisoryScope | `SCENE` |
| AdvisoryStatus | `ACTIVE` / `SUPERSEDED` / `WITHDRAWN` |
| AdvisoryActionType | `COURSE_CHANGE` / `SPEED_CHANGE` / `MAINTAIN_COURSE` / `MONITOR` / `UNKNOWN` |
| AdvisoryUrgency | `LOW` / `MEDIUM` / `HIGH` / `IMMEDIATE` |
| ChatDownlinkType | `PONG` / `CAPABILITY` / `LLM_PROVIDER_SELECTION` / `CHAT_REPLY` / `AGENT_STEP` / `SPEECH_TRANSCRIPT` / `CLEAR_HISTORY_ACK` / `EXPIRED_EXPLANATIONS_CLEARED` / `ERROR` |
| ChatUplinkType | `PING` / `CHAT` / `SPEECH` / `CLEAR_HISTORY` / `CLEAR_EXPIRED_EXPLANATIONS` / `SET_LLM_PROVIDER_SELECTION` |
| ChatAgentMode | `CHAT` / `AGENT` |
| AgentStepStatus | `RUNNING` / `SUCCEEDED` / `FAILED` / `FINALIZING` |
| CapabilityState | `pending` / `ready` / `unavailable` |
| LlmProviderId | `gemini` / `zhipu` |
| LlmTaskType | `explanation` / `chat` / `agent` |
| LlmQuotaStatus | `UNKNOWN` / `AVAILABLE` / `LIMITED` / `EXHAUSTED` |

## 8. 与 v1 的核心差异

- risk 从 WebSocket 广播改为 SSE 下行
- chat 从混合 risk/chat 单连接改为独立 WebSocket 连接
- explanation 从 `RiskObject.targets[*].risk_assessment.explanation` 拆出为 risk SSE 通道下的独立 `EXPLANATION` 事件
- speech 从 `CHAT + input_type=SPEECH` 改为独立 `SPEECH` 事件
- `message_id` 统一重命名为 `event_id`
- `reply_to_message_id` 统一重命名为 `reply_to_event_id`
- risk 重连策略明确为“只补最新一帧”

## 9. 实施备注

- 当前生效协议即本文档
- v1 已归档到 [docs/history/v0.5-mvp/event-schema/SCHEMA_V1.md](history/v0.5-mvp/event-schema/SCHEMA_V1.md)
- v2 已切换完成，前后端不得回退或混用 v1/v2 字段名
