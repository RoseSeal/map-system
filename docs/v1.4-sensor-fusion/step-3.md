# Step 3 — 接入风险、SSE 与 Agent

> upstream: [OVERVIEW.md](OVERVIEW.md) §Design、§Version-Level Definition of Done  
> prerequisite: [step-2](step-2.md)  
> target: 2026-12-05  
> status: draft

## 1. 目标与边界

启用 Fusion 后把 AIS 和两路观测接到同一协调器，用现有风险及 Agent 通路消费统一目标。默认配置下保留旧 AIS 入口。无需改风险阈值或对外载荷结构。

## 2. 文件与接口

| 文件（相对 Java 包根目录） | 改动 |
| --- | --- |
| `source/ais/mqtt/AisMessageListener.java`、`tracking/fusion/FusionIngress.java` | 启用后把两类输入交给协调器。单线程处理状态变更、封桶、提交、到期同步和停机；回调只入队。关闭时 AIS 仍直接进原 Dispatcher。 |
| `risk/pipeline/ShipDispatcher.java` | 增加独立入口 `dispatchSensorState`，共用入库及后续风险链。传感器位置投影采用 Fusion 检查结果，避免把位置测量抖动解释成 AIS 跳点。原 `dispatch` 继续执行原运动学检查。保留按目标的状态更新结果以及风险帧快照的审计关联。 |
| `risk/scheduling/SseKeepaliveScheduler.java`、`tracking/store/ShipStateStore.java` | 启用后将清理/刷新纳入同一写入序列，避免清理与封桶提交交错。复用已有 TTL、状态清理及 SSE 刷新；若需反馈清理 ID 给 Fusion，由原清理调用链显式回传。默认关闭时原清理调用时序保持。 |
| `llm/context/LlmRiskContextAssembler.java`、`llm/agent/advisory/AdvisoryOutputParser.java` | 核对并复用现有字符串目标 ID 和快照校验；测试覆盖匿名轨。若工具描述误将所有 ID 定义为 MMSI，仅修正相应描述。 |

仅旧数据运行显式打开 `fusion.own-ship-suppression.enabled`。正式运行保持关闭，审计元数据记录两项开关实际值。只要审计开关启用，AIS 旁路和 Fusion 通路均发出统一的风险帧审计，包括本船状态 UTC，供步骤 4 的时长对照。只有状态库成功接受更新才确认风险发布租期续期。用同一串行协调器处理定时封桶与清理通知。Fusion 自己持有的每来源质量信息随轨迹回收。风险帧审计关联使用 `snapshotVersion` 及 `risk_object_id`，同一风险对象 ID 重复时沿 SSE `event_id` 或实际发布版本号对照。CPA、航迹与 Agent 的内部 `targetMmsi` 等历史命名继续传递字符串。检查匿名 ID 可值传递、存取和快照匹配。

## 3. 验收

- 新增 `FusionIngressTest`，覆盖默认旁路、启用但只发 AIS、启用混合输入、时钟驱动与清理序列。固定 AIS 输入对照关闭与启用路径，帧顺序、状态、风险、CPA/TCPA 和 Agent 候选语义一致。开启时延迟单列。覆盖 Fusion 关闭且审计开启的 AIS 风险帧能用本船状态 UTC 对齐，不改变帧内容。
- 扩写 `ShipDispatcherTest` 和 `RiskStreamPublisherTest`，覆盖同一匿名 ID 跨帧、risk target、状态过期后派生缓存与 SSE 同步收敛、帧 ID 到轨迹时间的关联。对无有效航速/航向的暂定轨断言没有风险帧目标条目。
- 扩写 `LlmRiskContextAssemblerTest` 和 `AdvisoryOutputParserTest`，或在新增 `SensorRiskAgentIntegrationTest` 中使用真实确定性组件及本地模型替身，断言 WARNING 匿名目标进冻结快照、工具上下文及 `affected_targets`，并拒绝不存在的 ID。固定模型响应不需要服务密钥。

## 4. 码道智能体提示词

```text
在 CodeArts 码道实施 docs/v1.4-sensor-fusion/step-3.md。Java 路径相对 backend/map-service/src/main/java/com/whut/map/map_service。修改 source/ais/mqtt/AisMessageListener.java、risk/pipeline/ShipDispatcher.java、risk/scheduling/SseKeepaliveScheduler.java，新增 tracking/fusion/FusionIngress.java。若需清理 ID 反馈，修改 tracking/store/ShipStateStore.java 及相关调用点。串行执行封桶、投影提交和清理，默认关闭时沿用现有 AIS 接入与运动学检查；启用时 AIS 赢家从原入口提交，传感器位置投影使用独立入口并复用余下风险链。按 step-4 日志字段补齐结构化关联，保证 Fusion 开或关时均能独立开启审计并记录本船状态 UTC，必要时触及 risk/transport/RiskStreamPublisher.java。检查 llm/context/LlmRiskContextAssembler.java、llm/agent/advisory/AdvisoryOutputParser.java 的字符串 ID 传递，除测试发现的具体假设外复用现有实现。
在对应测试包新增 FusionIngressTest 和 SensorRiskAgentIntegrationTest，扩写 ShipDispatcherTest、RiskStreamPublisherTest、LlmRiskContextAssemblerTest、AdvisoryOutputParserTest，覆盖本步 §3。运行 cd backend/map-service && mvn -B -Dtest=FusionIngressTest,SensorRiskAgentIntegrationTest,ShipDispatcherTest,ShipStateStoreTest,ShipTrajectoryStoreTest,RiskStreamPublisherTest,RiskAssessmentEngineTest,LlmRiskContextAssemblerTest,AdvisoryOutputParserTest test。核对测试全部通过，回报变更、AIS 对照差异与码道会话记录，完成本步后停下。
```

## Active Deviations

待实现时记录。
