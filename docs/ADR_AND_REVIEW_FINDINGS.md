# Architecture Decisions and Review Findings

> 用途：记录当前稳定架构决策，以及围绕这些决策沉淀出的实现级 review finding
> 最后更新：2026-12-09（新增 ADR-018 advisory 到期续发、撤回与规则备用提示）
> 关系说明：架构概览以 `docs/ARCHITECTURE.md` 为准；协议真值以 `docs/EVENT_SCHEMA.md` 为准；本文档承接关键设计取舍与相关复盘结论

---

## 一、Architecture Decisions (ADR)

### ADR-001

内部统一可信实体使用 `ShipStatus`

Reason:
解耦 AIS / CV / radar 等异构数据源，统一领域层输入模型。

### ADR-002

LLM 能力通过 `LlmClient` 接口抽象

Reason:
隔离具体厂商实现，支持 Gemini / 智谱切换，并降低上层业务对模型供应商的耦合。

### ADR-003

LLM 服务提供商通过配置切换

Reason:
使用 `@ConditionalOnProperty` 控制实现装配，便于环境切换、实验对比与故障降级。

### ADR-004

语音输入链路采用 Backend-orchestrated 方案

Trade-off: 语音输入链路方案选择

#### 可选方案

##### 方案一：Frontend-first

```text
Browser MediaRecorder
  -> whisper-server
  -> 返回转写文本
  -> 前端确认 / 修正
  -> 现有 WebSocket CHAT
  -> map-service 调 LLM
  -> 前端文字显示 + SpeechSynthesis 播报
```

##### 方案二：Backend-orchestrated

```text
Browser MediaRecorder
  -> map-service
  -> whisper-server
  -> map-service 获取 transcript
  -> map-service 调 LLM
  -> map-service 推送给前端
  -> 前端文字显示 + SpeechSynthesis 播报
```

#### 评估维度

##### 1. 延迟

- 两种方案的主耗时都在音频采集、ASR 推理与 LLM 推理，链路多一跳通常不是主要瓶颈。
- 方案二相比方案一，多了一层 `map-service -> whisper-server` 中转，但在本机、局域网或同机容器部署下，这部分通常只是小头。
- 结论：延迟基本一致。方案二不会因为多一层编排而天然显著变慢。

##### 2. 架构清晰度

- 方案一由前端负责更多编排逻辑，包括调用 ASR、处理 transcript，再调用现有 CHAT 链路。
- 方案二由 `map-service` 统一承担 orchestration，ASR、LLM、结果推送均由后端统一编排。
- 对当前系统而言，`map-service` 已经是 risk、LLM、WebSocket 的中枢，语音链路继续收归后端，整体职责边界更一致。
- 结论：方案二更优，更符合现有系统的 backend-centered orchestration 风格。

##### 3. 流式拓展（Streaming ASR）

- 方案一更容易先做前端侧流式试验，前端可以先拿 partial transcript，确认后再发给后端，交互更灵活。
- 方案二也可以支持流式，但复杂度会明显上升，主要增加在：
- speech session 状态管理。
- chunk / frame 协议设计。
- partial / final transcript 语义管理。
- LLM 触发时机控制。
- WebSocket 消息 schema 扩展。
- 这些增加的主要是实现复杂度和状态复杂度，不主要是推理延迟。
- 结论：方案一的流式拓展更轻；方案二并非不能做，但会更复杂。相对当前非流式实现，方案二若扩展到稳定可用的流式版本，整体复杂度可视为约 1.5x 到 2x，复杂度主要集中在协议、状态管理和触发策略，而不是性能本身。

#### 最终选择

选择方案二：Backend-orchestrated。

##### 选择原因

- 与当前系统架构一致，前后端职责更清晰。
- `map-service` 统一编排 ASR + LLM，更利于后续日志、审计、容错与 Provider 替换。
- 当前 v2 协议已将语音输入收敛为独立 `SPEECH` 消息类型，后端统一处理转写与后续问答，比前端自行拼接多段链路更稳定。
- 当前阶段优先目标是先将真实链路干净跑通，而不是优先追求流式体验。

##### 当前判断

- P1 已完成方案二的非流式版本。
- 当前语音输入链路已接入 `whisper.cpp`，并由 `map-service` 统一完成 ASR、LLM 调用与结果推送。
- 若后续真实测试发现转录错误率较高、交互等待感明显，或需要边说边看 partial transcript，再评估是否引入流式 speech session。

#### 模型选择注意事项

##### 1. Whisper 的适用性

- `whisper.cpp` 适合作为当前阶段的本地 ASR backend，便于 Docker 化、本地部署和快速接入。官方 server 示例支持通过 Docker 运行 `whisper-server`，并支持 `--prompt` 初始提示等参数。
- 但 Whisper 本质上是通用型 multilingual ASR，不应直接假设其就是中文航运场景的最终最优解。OpenAI 对 Whisper 的定位也是 general-purpose speech recognition。

##### 2. 航运专业词汇风险

- 航运专业词汇如 `CPA`、`TCPA`、船名、航道名等，Whisper 可能发生转写偏差，例如把缩写识别为普通中文词或其他英文片段。
- 可优先尝试通过 `prompt / initial prompt` 向模型注入领域词表或示例短语，以降低术语误识别风险。`whisper.cpp` server / CLI 均支持 `prompt` 参数。

##### 3. 中文场景必须做 A/B Test

- 项目面向中国内河真实船员，中文口语、口音与行业词都可能显著影响 ASR 表现。
- 因此不能只押注 Whisper 一家，必须与中文系模型进行 A/B test，例如 FunASR / SenseVoice 路线，作为真实效果对照。

##### 4. 优先级判断

- 若真实测试中转录错误率较高，优先应提升模型能力、词表适配与音频质量，而不是第一时间将希望寄托在流式化上。
- 流式主要改善的是交互体验和反馈速度，不天然等于更高识别精度。

### ADR-005

实时事件协议采用 `risk = SSE`、`chat = WebSocket` 的双连接方案

Trade-off: 风险广播与会话交互协议拆分

#### 背景问题

- `risk` 与 `chat` 复用单条 WebSocket 连接时，广播事件与会话消息语义混杂。
- LLM 解释同步阻塞在风险主链路中，会直接放大风险帧推送延迟。
- 协议字段职责不清，前后端类型与实现容易漂移。

#### 可选方案

##### 方案一：继续使用单 WebSocket 承载全部事件

- 优点：连接数少，初始接入成本低。
- 缺点：广播与会话复用同一 transport，协议边界模糊；需要自行处理重连、事件去重与序号语义。

##### 方案二：风险流与聊天流拆分

- `risk` 使用 SSE：`/api/v2/risk`
- `chat` 使用 WebSocket：`/api/v2/chat`

#### 评估维度

##### 1. 连接语义

- `risk` 本质是无会话、单向下行的广播快照与异步解释事件。
- `chat` 本质是带会话语义的双向交互。
- 结论：两类流量的通信模型不同，拆分后职责边界更清晰。

##### 2. 可靠性与前端复杂度

- SSE 原生支持自动重连与 `Last-Event-ID`，适合风险流的最新态同步。
- WebSocket 保留给 `CHAT` / `SPEECH`，避免在广播通道上浪费双向能力。
- 结论：`risk` 使用 SSE 后，前端连接管理与乱序保护成本更低。

##### 3. 主链路延迟

- 风险快照与 LLM 解释拆分后，可形成“快路径同步推送风险、慢路径异步生成解释”的结构。
- 这比在主链路中同步等待 LLM 更符合实时预警系统诉求。
- 结论：拆分连接与拆分事件流是同一方向上的架构收敛。

#### 最终选择

选择方案二：`risk = SSE`，`chat = WebSocket`。

##### 选择原因

- 让广播风险与会话交互各自使用更匹配的 transport。
- 让 `RISK_UPDATE` 与 `EXPLANATION` 成为独立事件，而非将解释内嵌在风险帧中。
- 为协议版本化、事件统一建模与后续 schema 演进提供更稳定的基础。

##### 当前状态

- v2 协议已实施，当前生效文档为 `docs/EVENT_SCHEMA.md`。
- 风险通道使用 SSE，下发 `RISK_UPDATE`、`EXPLANATION` 与 `ERROR`。
- 聊天通道使用 WebSocket，承载 `CHAT`、`SPEECH` 及对应回复事件。

### ADR-006

实时风险帧发布采用“同一服务端发布序列内，先完成 current-state context 切换，再广播 `RISK_UPDATE`”的轻量同步提交模型

Trade-off: 风险帧发布与 `RiskContextHolder` 更新的提交顺序

#### 背景问题

- 风险快照由 MQTT 主链路与 cleanup 刷新链路并发产生。
- chat / explanation 读取的是 latest-only 的 `RiskContextHolder`，其语义是“当前世界状态”，而不是历史版本缓存。
- 若风险帧广播与 `RiskContextHolder` 更新没有统一提交边界，会出现前端与 chat 对“当前态势”看到不同版本的问题。

#### 可选方案

##### 方案一：先广播风险帧，再更新 `RiskContextHolder`

- 优点：风险帧尽快对外发送，发布线程上没有额外同步提交步骤。
- 缺点：会制度化地产生“前端已看到新帧、chat 仍读旧 context”的窗口；该窗口不是概率问题，而是顺序定义带来的必然结果。

##### 方案二：单一事件源，多个 listener 并行消费

```text
RiskFrameEvent published
  ├── Listener A -> broadcast risk frame
  └── Listener B -> update RiskContextHolder
```

- 优点：事实载体只有一份，结构上较整洁。
- 缺点：单一事件源只解决“事实构造一份”，不解决“不同观察者何时看到这份事实”。
- 若 listener 并行或异步消费，则仍会出现可观察顺序漂移；而“最多只差 1 帧”的判断只是乐观假设，不是机制保证。
- 若要让异步 listener 成立，必须额外加入背压、丢弃中间帧、deadline 对齐或显式串行化等机制，复杂度显著上升。

##### 方案三：在同一发布序列内，先同步提交 context，再广播风险帧

```text
build RiskFrame
  -> enter RiskStreamPublisher single-thread sequence
  -> assign snapshotVersion
  -> beforePublish(snapshotVersion)
       -> publish RiskAssessmentCompletedEvent
       -> synchronous LlmRiskEventListener updates RiskContextHolder
  -> broadcast RISK_UPDATE
```

- 优点：latest-only current-state 语义最直接；chat 与风险帧共享同一个服务端提交边界。publisher 线程承担的同步工作上界可预测，不是不确定性风险。
- 缺点：publisher 线程承担一小段同步工作，必须严格控制该链路持续保持轻量、非阻塞。

#### 评估维度

##### 1. current-state 一致性

- 系统目标不是“历史帧问答”，而是“LLM 解释当前态势”。
- 在这一目标下，`RiskContextHolder` 必须始终表示 latest-only 当前态势。
- 结论：不能接受“前端已看到最新帧，但 chat 仍基于上一帧回答”这一类帧级漂移。

##### 2. 复杂度

- 异步 listener / 双消费者模型要想可靠成立，必须额外设计慢消费者处理策略。
- 这些机制相对于一次内存写级别的 context 刷新而言，复杂度明显过高。
- 结论：为极轻量同步操作引入异步消费基础设施，不符合当前问题规模。

##### 3. 实时性

- 风险帧不应因为 LLM explanation 或重逻辑而被显著延后。
- 但在广播前完成一次内存级、可预测的小成本提交，是可接受的。
- 结论：应避免的是“重逻辑阻塞发布线程”，而不是“任何同步提交步骤”。

#### 最终选择

选择方案三：在 `RiskStreamPublisher` 的单线程发布序列内，先完成轻量同步提交，再广播风险帧。

##### 选择原因

- latest-only `RiskContextHolder` 与 `RISK_UPDATE` 需要共享同一个服务端提交点。
- `RiskContextHolder` 更新本身是轻量内存操作，不值得为其单独设计异步消费模型。
- explanation 已经是独立异步旁路；需要保持同步的仅是 current-state commit，而不是整个 LLM 链路。

##### 实现约束

- `beforePublish` 链路只允许：
  - 分配 `snapshotVersion`
  - 发布内部风险完成事件
  - 由同步 `LlmRiskEventListener` 刷新 `RiskContextHolder`
- `beforePublish` 不得执行：
  - LLM 远程调用
  - 阻塞等待 future / timeout
  - 重计算
  - 任何不可预测的长耗时逻辑
- explanation 触发继续作为异步旁路，收敛在 `LlmTriggerService` / `LlmExplanationService` 的 executor 中。

##### 明确否决的方向

- 不采用“先推帧，再更新 context”，因为它会制度化地引入帧级 current-state 漂移。
- 不采用“事件发布后由两个并行 listener 各自消费即可自然对齐”的表述，因为该方案没有提供可观察一致性的上界保证。
- 不为本步引入历史快照缓存、多版本 context holder 或 `snapshotId` 问答协议；若未来需要历史问答，应作为独立 history retrieval 能力设计。

### ADR-007

法规知识增强与历史危险场景检索优先采用 `GraphRAG`，而不是普通 RAG

**背景**：

- 系统后续知识增强不只面向法规条文召回，还需要让 LLM 参考历史危险场景及其处置。
- 两类知识都不只是孤立文本片段，而包含明显的实体、关系与推理链，例如：会遇类型、责任角色、规则条款、动作建议、历史场景、处置结果。

**可选方案**：

- 方案 A：普通 RAG。以文本切块和向量相似度检索为主，再将召回片段拼接给 LLM。
- 方案 B：`GraphRAG`。围绕法规条文、避碰规则、危险场景、角色责任与处置结果建立实体关系图谱，按当前风险场景检索相关子图。

**评估**：

- 普通 RAG 适合“找相似文本”，但对“规则依据 -> 责任关系 -> 建议动作”以及“当前态势 -> 相似历史场景 -> 处置结果”的多跳关联表达较弱。
- 本项目的目标不是通用问答，而是为风险解释与建议提供可追溯依据和相似案例参考；知识的核心价值在关系链，而不只在段落本身。
- `GraphRAG` 的建模与维护成本更高，但更符合本项目后续对法规关系和历史场景关系的使用方式。

**决策**：

- 在该方向上优先规划 `GraphRAG`，不再以普通 RAG 作为默认落地目标。

**实现约束**：

- `GraphRAG` 仅作为知识增强与依据检索层，不替代底层确定性风险计算。
- 图谱范围优先聚焦法规条文、会遇类型、责任角色、动作建议与历史危险场景，不扩展为通用知识库。


### ADR-008

对话重答采用非破坏式语义：成功后替换，失败时保留旧回答可恢复

Trade-off: 对话重答（regenerate）的状态管理模型

#### 背景问题

用户需要对 LLM 最后一轮回答不满意时发起重答。核心问题是：在新回答生成期间，旧的 USER/ASSISTANT 对话应该处于什么状态？

#### 可选方案

##### 方案一：破坏式替换（先删后建）

```text
用户触发重答
  -> 后端删除最后一组 USER/ASSISTANT
  -> 写入新的 USER 消息
  -> 调用 LLM 生成新回答
  -> 新回答写入
```

- 优点：实现简单，`ConversationMemory` 无需暂存旧内容。
- 缺点：新回答生成期间旧内容已销毁；LLM 失败、超时或用户主动中断时，上一轮有效回答永久丢失，无任何恢复路径。

##### 方案二：非破坏式替换（保留旧内容直至新回答成功）

```text
用户触发重答
  -> 后端读取并暂存最后一组 USER/ASSISTANT 作为回退基线
  -> 写入新的 USER 消息，调用 LLM
  -> 新回答成功 -> 原子替换旧内容
  -> 新回答失败 -> 不销毁旧内容，返回失败结果，前端可 restore
```

- 优点：失败时存在有界回退路径，用户可恢复上一轮有效回答；新回答成功后原子替换，外部视角干净。
- 缺点：`ConversationMemory` 在 LLM 调用期间需要暂存两套状态，实现略复杂。

##### 方案三：乐观替换（立即替换，失败时回滚）

```text
用户触发重答
  -> 后端立即替换旧内容，写入新 USER 消息
  -> 调用 LLM
  -> 失败时 rollback，恢复被替换的旧内容
```

- 优点：与方案一复杂度接近，且有恢复路径。
- 缺点：回滚机制与方案二本质相同，但暴露窗口期更长（替换发生在 LLM 调用前，而不是成功后）；在分布式或并发请求场景下回滚的正确性更难保证。

#### 评估维度

##### 1. 失败时的数据安全性

- 方案一失败 = 无条件数据丢失；在实时航运助手场景中，上一轮"AI 告知目标 A 需警惕"的回答丢失后用户无感知，存在安全隐患。
- 方案二/三在失败时均有恢复路径；方案二因回退基线在替换发生前已就绪，正确性边界更清晰。

##### 2. "回退"的轻量边界

- 失败时可恢复的旧回答仅作为**轻量级单步回退**，不是正式的对话分支或版本树。
- 不需要为每次重答维护完整历史版本；一旦成功替换，旧内容无需保留。
- 这一边界选择避免了版本树带来的历史时态与当前风险快照不一致问题（越早的历史轮次越容易与当前态势脱节）。

##### 3. 扩展性

- 第一阶段：`regenerate=true` 表示"重答最后一轮"，无需目标消息 ID。
- 第二阶段预留：`regenerate_target_message_id` 扩展为按指定轮次回滚重答；需要为消息引入稳定 ID 体系，复杂度独立上升，不与第一阶段耦合。
- 不用单一字段的特殊值承载全部语义，预留字段扩展路径。

#### 最终选择

选择方案二：非破坏式语义，成功后原子替换，失败时旧回答可恢复。

##### 选择原因

- 系统定位为实时航运风险助手，上一轮有效回答具有操作参考价值，不应因重答失败而丢失。
- 暂存旧内容的额外复杂度（`ConversationMemory.removeLastRound` 延迟至成功后执行）可控且有界。
- 回退不是版本树，是单步保险：实现代价低，但避免了破坏式语义在失败时的不可逆风险。

##### 实现约束

- 后端 `ConversationMemory` 在 `regenerate=true` 时：读取最后一组 USER/ASSISTANT 但不立即删除；LLM 成功返回后再原子替换；LLM 失败时不修改历史，返回失败结果。
- 前端 store：发送重答请求后，旧的最后一组 user+assistant 消息标记为"待替换"；成功回包后替换；失败时展示失败态并提供 restore 入口。
- 失败可恢复的旧回答仅保留至下一次成功重答或用户主动清空会话，不长期维护分支。

### ADR-009

风险 SSE 中 `RISK_UPDATE` 与环境状态更新拆分，安全等深线采用 HTTP command + SSE authoritative state broadcast

Trade-off: 风险快照与环境状态的事件边界

#### 背景问题

- 当前 `RISK_UPDATE` 同时承载船舶风险快照与 `environment_context`。这使 `RISK_UPDATE` 变成过宽的上帝消息。
- 天气、区域天气、安全等深线、水文摘要与环境告警并不都由 AIS 触发；当 AIS 停止推送时，天气更新、安全等深线更新与天气过期清除均无法通过下一帧 `RISK_UPDATE` 同步到前端。
- 安全等深线由前端交互发起，但后端持有全局运行时真值；该状态既不是纯前端 local state，也不是纯后端后台更新。
- 若继续让 `RISK_UPDATE` 与新增环境事件同时携带同一份 `environment_context`，会引入双写一致性、前端优先级与测试断言复杂度。

#### 可选方案

##### 方案一：继续使用 `RISK_UPDATE` 承载全部状态，使得非 AIS 状态变化也可触发下发

- 优点：协议表面上最少，前端仍只消费一个主事件。
- 缺点：环境状态被 AIS 风险管线节奏绑架；非 AIS 状态变化将导致 AIS 状态重复触发；上帝消息继续扩张。

##### 方案二：并行新增 `ENVIRONMENT_UPDATE`，但 `RISK_UPDATE` 继续携带完整 `environment_context`

- 优点：兼容迁移成本较低，旧前端仍可从 `RISK_UPDATE` 读取环境字段。
- 缺点：同一环境事实存在两个下发位置，必须定义冲突优先级、版本一致性与重复 merge 规则；长期会扩大语义混乱。

##### 方案三：直接切分 `RISK_UPDATE` 与 `ENVIRONMENT_UPDATE`

```text
AIS / risk pipeline changed
  -> ENVIRONMENT_UPDATE（若本船位置导致 effective environment 变化）
  -> RISK_UPDATE（引用 environment_state_version，不携带 environment_context）

Weather changed / expired
  -> ENVIRONMENT_UPDATE

Safety contour PUT / reset
  -> update backend state
  -> ENVIRONMENT_UPDATE
```

- 优点：按状态来源和触发因果切分事件；环境状态不再依赖 AIS 帧；前端分别维护 risk state 与 environment state，职责清晰。
- 缺点：是协议变更，需要同步更新 `docs/EVENT_SCHEMA.md`、后端 payload、SSE publisher、前端类型、store 与测试夹具。

#### 评估维度

##### 1. 状态所有权

- `RISK_UPDATE` 的所有权在风险管线，核心是 own ship、targets、risk assessment 与 governance。
- `ENVIRONMENT_UPDATE` 的所有权在环境上下文，核心是 safety contour、weather、weather zones、hydrology 与 environment alerts。
- 安全等深线写入由前端发起，但一旦写入成功，后端运行时状态是唯一权威；因此其后续同步属于 authoritative state broadcast，而不是前端本地 optimistic state。

##### 2. Transport 选择

- 安全等深线写入使用 HTTP `PUT` / reset 使用 HTTP `POST`，因为它是明确的 command / response 交互，HTTP response 可以作为发起方 ack。
- 环境状态变化通过 risk SSE 连接下发 `ENVIRONMENT_UPDATE`，因为它是后端权威状态的单向广播，且需要同步给所有已连接前端。
- 不为安全等深线改用 WebSocket。WebSocket 当前承载 chat / speech / provider selection 等会话交互；将环境配置写入迁入 WebSocket 会让 chat 通道扩张为第二个上帝通道。

##### 3. 切分粒度

- 不继续细拆为 `WEATHER_UPDATE`、`HYDROLOGY_UPDATE`、`SAFETY_CONTOUR_UPDATE`。
- `active_alerts` 是 weather 与 hydrology 的合成结果；`hydrology` 依赖 own ship 位置与 safety contour；`effective weather` 依赖 own ship 位置与 weather zones。
- 前端需要的是同一版本的一份完整环境快照，而不是多个字段级 patch 自行 merge。

#### 最终选择

选择方案三：直接切分 `RISK_UPDATE` 与 `ENVIRONMENT_UPDATE`。

##### 选择原因

- 环境状态与风险状态的触发源不同，不应长期绑定在同一个 `RISK_UPDATE` 上。
- 当前项目仍处于内部 v1.0 协议演进期，没有外部稳定客户端兼容压力；直接切分比长期并行更清晰。
- `ENVIRONMENT_UPDATE` 以完整 `environment_context` 快照下发，避免字段级 patch merge 与局部事件顺序问题。
- `RISK_UPDATE` 通过 `environment_state_version` 引用当前环境版本，避免重复携带同一份环境 payload。

##### 实现约束

- `RISK_UPDATE` 不再携带 `environment_context`；仅携带 `environment_state_version` 作为引用。
- `ENVIRONMENT_UPDATE` 携带：
  - `event_id`
  - `timestamp`
  - `environment_state_version`
  - `reason`
  - `changed_fields`
  - `environment_context`
- `reason` 至少覆盖：
  - `WEATHER_UPDATED`
  - `WEATHER_EXPIRED`
  - `SAFETY_CONTOUR_UPDATED`
  - `SAFETY_CONTOUR_RESET`
  - `OWN_SHIP_ENV_REEVALUATED`
- `EnvironmentContextService` 应成为唯一环境组装点，负责读取 `SafetyContourStateHolder`、`WeatherContextHolder`、own ship 位置与 hydrology 查询结果，并统一生成 `environment_context` 与 `active_alerts`。
- AIS 位置变化导致 effective environment 变化时，服务端应先发布对应 `ENVIRONMENT_UPDATE`，再发布引用该版本的 `RISK_UPDATE`。
- `RiskStreamPublisher` 的 replay 策略应分别缓存最新 risk snapshot 与最新 environment snapshot；新 SSE 连接需要拿到两类当前态。
- 前端 store 应拆分 risk setter 与 environment setter；`ENVIRONMENT_UPDATE` 整体替换 environment，不做字段级 patch merge。

##### 明确否决的方向

- 不将安全等深线写入改为 WebSocket；HTTP command + SSE authoritative broadcast 更符合当前无会话全局状态模型。
- 不长期保留 `RISK_UPDATE.environment_context` 与 `ENVIRONMENT_UPDATE.environment_context` 双下发。
- 不把环境更新继续拆成 weather / hydrology / safety contour 多个字段级事件，除非后续出现高频大 payload、独立 replay 或 per-client 环境状态需求。

### ADR-010

Agent loop 内的快照一致性采用"边界深拷贝"模型，不全面改造上游 DTO 为不可变结构

Trade-off：agent loop 启动后所读取的 risk / environment 上下文必须是冻结的，否则多轮工具调用之间可能读到不一致状态。

#### 可选方案

##### 方案一：全面把 `LlmRiskContext`、`TargetDerivedSnapshot`、`CpaTcpaResult`、`EncounterClassificationResult`、`TargetRiskAssessment`、`CvPredictionResult` 等改造为 record / 不可变结构

- 优点：捕获引用即冻结，零运行时拷贝开销，语义最干净。
- 缺点：上述类型由 risk pipeline 与 LLM context 双侧消费，全面改造会牵连 assembler、context formatter、explanation cache、existing tests；且 `RiskContextHolder` 的语义本意是"latest-only 可被整体替换"，并非"内容不可变"。改造范围远超 agent track。

##### 方案二：仅在 agent loop 边界一次性深拷贝构造 `AgentSnapshot`

- 优点：成本仅集中在 `AgentSnapshot` 构造点；对 risk pipeline 与既有 DTO 零侵入；后续若决定改造 DTO，可在不破坏 agent loop 的前提下渐进迁移。
- 缺点：每次 agent loop 启动多一份对象拷贝；`AgentSnapshot` 自身要承担"哪些字段需要拷贝"的边界知识。

#### 决策

采用方案二：`AgentSnapshot` 在 loop 启动时一次性深拷贝构造，loop 内所有工具一律读 `AgentSnapshot` 而非 live state。`RiskContextHolder` 与 `DerivedTargetStateStore` 不改动其当前可变 DTO 形态。

#### 理由

- 在哪一层付一致性代价更合适：agent loop 是该一致性需求的唯一来源，把代价收口在边界比反向波及上游 pipeline 更小、更可逆。
- agent loop 启动开销已经是当前单次 explanation 的 2–5 倍，深拷贝增量在该量级下可忽略。
- 后续若 risk DTO 自然演进为 record（如 Lombok 移除、Java record 普及），可平滑替换 `AgentSnapshot` 内部实现而不改变其消费契约。

#### 明确否决的方向

- 不允许工具内"持有 holder 引用 + 自行复制"——一致性边界必须在 orchestrator 一处保证。
- 不允许把 `AgentSnapshot` 暴露给 advisory 之外的服务复用（避免成为新的事实来源）。

### ADR-011

Advisory 走独立 SSE 事件类型 `ADVISORY`，不复用 `EXPLANATION`

Trade-off：场景级 AI 航行建议是否复用现有解释事件，还是独立成新事件类型。

#### 可选方案

##### 方案一：复用 `EXPLANATION`，在 payload 中加 `kind=ADVISORY` 区分

- 优点：前端 store / SSE handler 不必新增分支；schema 表面变更最小。
- 缺点：`EXPLANATION` 当前语义是"按 target_id 的风险解释"，advisory 是"场景级建议（含规则引用与机动假设）"，二者在订阅、生命周期、`SUPERSEDED` 归档语义上都不同；统一事件后前端不得不按 `kind` 字段二次分流，store 形状被迫双形态化。

##### 方案二：新增 `ADVISORY` 事件类型，独立 payload 与生命周期

- 优点：事件类型即语义类型，前端 store 可保持单职责；advisory 的 `supersedes_id`、`valid_until`、`evidence_items` 等不污染 explanation；后续 advisory 协议演进（多目标聚合、流式中间步骤）不会回溯影响 explanation。
- 缺点：schema 表面新增一类事件；前端需要新增 advisory store / 渲染路径。

#### 决策

采用方案二，引入 `ADVISORY` 事件类型与配套错误码 `ADVISORY_SCHEMA_FAILED`。

#### 理由

- "事件类型 = 语义类型"是 v2 协议的基础设计原则（参见 ADR-005）；按 `kind` 字段二次分流违背该原则。
- advisory 的生命周期模型（旧条目被新 advisory 标记为 `SUPERSEDED` 并归档）与 explanation（按目标 latest-only 缓存）天然不一致。
- 独立事件让 advisory 协议未来扩展（流式中间步骤、多 advisory 同时活跃）有空间，不需要回头改 explanation 兼容路径。

#### 明确否决的方向

- 不在 chat 通道下发 advisory：advisory 是系统驱动的场景级广播，不绑定单个会话；走 risk SSE 与现有 risk-side 事件保持一致。
- chat agent 路径的工具调用过程通过 WebSocket `AGENT_STEP` 体现，与 advisory 解耦，不复用 `ADVISORY` 事件。

### ADR-012

COLREGS Part B 知识表示采用进程内规则图，外部图数据库与历史案例图推迟

Trade-off：v1.0 引入 `query_regulatory_context` 工具时，规则知识的表示与存储形态选择。

#### 可选方案

##### 方案一：直接接入外部图数据库（Neo4j 等）

- 优点：与最终目标形态一致；版本化、查询语言、可视化工具完整。
- 缺点：v1.0 规则数据仅 Rules 4–19 数十条事实，引入外部组件需要部署、连接配置、迁移脚本与运维成本；且历史案例图、相似度检索、版本化引用尚未具备数据，单独为 Part B 引入外部存储不符合"按需引入"原则。

##### 方案二：在 map-service 进程内用 in-memory 数据结构表示

- 优点：零部署成本；与现有 advisory 主线一起部署；查询延迟最低；测试无外部依赖。
- 缺点：规则更新需要重启服务；不能支撑多服务共享；不天然版本化。

#### 决策

采用方案二，但通过 `GraphQueryPort` 抽象隔离查询接口与存储实现；外部图存储与历史案例图谱推迟到 v1.1+。

#### 理由

- 当前规则数据规模与变更频率不需要外部存储；为面向"未来可能的扩展"提前付运维代价，违反按需引入原则（参见 ADR-007 中关于 GraphRAG 的整体路线判断）。
- `GraphQueryPort` 抽象保证后续接入 Neo4j / 历史案例图时，advisory 主线代码与工具实现不变；切换路径在工程上是无损可逆的。
- v1.0 advisory 的 `evidence_items` 已可承载规则引用，验证了在小规模 in-memory 图上完成"可审计法规依据"是可行的。

#### 明确否决的方向

- 不让 advisory 工具直接持有 `ColregsGraph` 实例：所有查询统一走 `GraphQueryPort`。
- 不在 v1.0 引入 COLREGS Part A / Part C / Part D 等条款，避免规则集合范围漂移；`query_regulatory_context` 当前明确只覆盖 Part B（Rules 4–19）。
- 不引入"先普通 RAG、再 GraphRAG"过渡路径（与 ADR-007 一致）。

### ADR-013

历史案例 GraphRAG 采用独立 port + HTTP sidecar + LightRAG 文件型本地存储，评测作为非门槛验证 track

Trade-off：v1.1 落地历史相似案例检索时，需要在复用既有法规图抽象、引入外部图数据库、或增加独立案例检索分支之间选择。

#### 可选方案

##### 方案一：复用 `GraphQueryPort` 与 `MemoryGraphAdapter`

- 优点：接口数量少，沿用 v1.0 COLREGS 规则图的进程内实现。
- 缺点：法规图是确定性小规模规则检索，历史案例图是带相似度、LLM 抽取与外部索引的经验性检索；二者失败模式、延迟预算、开关粒度和返回结构不同。合并接口会让法规工具承担案例检索的不确定性。

##### 方案二：新增 `HistoricalCaseQueryPort`，Java 侧通过 HTTP adapter 调用 Python sidecar

- 优点：案例检索与法规检索边界清晰；`llm.case-graph.enabled` 可单独控制该分支；Java 主服务只负责 DTO 映射、超时和 source-grounding，不内嵌 LightRAG 细节。HTTP sidecar 形态与既有 `whisper` 副服务一致，可避免每次工具调用 subprocess 冷启动。
- 缺点：新增一个顶层 Python 服务和索引 bootstrap 步骤；端到端联调依赖 sidecar 健康状态与 LLM/embedding 凭证。

##### 方案三：直接引入生产级 Neo4j 或复用现有 `postgis`

- 优点：Neo4j 与图数据库路线更接近长期生产形态；复用 `postgis` 表面上可减少服务数量。
- 缺点：当前 `postgis/postgis:17-3.4` 镜像不包含 LightRAG PostgreSQL 后端所需的 pgvector 与 Apache AGE 扩展，低成本复用路径不成立；Neo4j 对课堂 demo 与 12 条合成案例语料过重，会提前引入部署、鉴权和高可用问题。

#### 决策

采用方案二：新增 `HistoricalCaseQueryPort` 与 `LightRagCaseGraphAdapter`，由 Java 侧通过 HTTP 调用顶层 `graphrag-service/` LightRAG sidecar。sidecar 使用 LightRAG 默认文件型本地存储（NetworkX + nano-vectordb + 本地 JSON），索引产物落在 `graphrag-service/runtime/index/`，可由合成案例语料离线重建。

#### 理由

- `GraphQueryPort` 继续只表达 COLREGS Part B 规则图，保持确定性法规依据链路稳定；历史案例检索通过独立 port 表达其外部检索、相似度召回和失败降级语义。
- HTTP sidecar 保持与 `whisper` 副服务同类的部署模型，既隔离 Python/LightRAG 依赖，又避免工具调用期间频繁启动 Python 进程。
- LightRAG 文件型本地存储足以支撑 v1.1 的合成案例 demo 与课程评测；复用 `postgis` 会变成基础镜像改造，Neo4j 则把生产化运维成本提前到 demo 阶段。
- LLM-as-judge 评测可验证检索质量与代价，但评分不作为产品发布门槛；检索/生成沿用智谱配置，judge 走非智谱本机 CLI（默认 Gemini CLI），降低同源偏差。

#### 明确否决的方向

- 不把历史案例检索合并进 `GraphQueryPort` 或 `MemoryGraphAdapter`。
- 不为 v1.1 引入 Neo4j、Postgres 图扩展、鉴权或高可用部署。
- 不把 `evidence_items` 从 `string[]` 升级为结构化对象；历史案例 evidence 通过 `[source: historical_case]` 与返回 `case_id` 溯源。
- 不将 LLM-as-judge 分数作为 release gate；评测仅作为课程汇报与方法验证材料。

### ADR-014

目标船航迹预测从 CV 升级为学习型模型，采用 offline-first 验证 + 独立预测 port + 推理 sidecar 集成，下游 CPA/TCPA 主链路不变

Trade-off：v1.2 要把弯道场景表现更好的学习型预测器引入风险引擎，需要在"直接改写 `CvPredictionEngine`"、"离线先验证再以可替换部件集成"、"以裸预测精度还是下游风险改善为验收口径"上取舍。

#### 决策

- **offline-first**：先在真实内河 AIS（NBSDC 武汉长江段）上离线验证学习型预测能否改善下游风险，再谈集成；验证结论为正（FDE −28.3%，真危险漏报 12.2%→8.6%，弯道桶 16.5%→11.4%）后，才立集成 step。离线工作与产物落在顶层 `trajectory-service/`。
- **独立预测 port + sidecar**：集成复用 v1.1（ADR-013）范式——抽 `TrajectoryPredictionPort`，`CvPredictionEngine` 与学习型 adapter 并存、受独立 feature flag 控制；学习型预测经 Python 推理 sidecar 以 HTTP 提供，Java adapter 映射为与 `CvPredictionResult` 等价的预测轨迹点序列。
- **下游不改**：预测轨迹喂既有 `PredictedCpaTcpaCalculator`，`CpaTcpaEngine` 与多因子评分语义不变；预测器是可替换部件。
- **验收口径**：以下游 CPA/TCPA 风险预警（尤其真危险漏报率）的改善为贡献落点与验收信号，不以裸 ADE/FDE 为准。

#### 理由

- CV 直线外推在内河弯道有结构性偏差，其误差沿更长时域与更弯航段累积——这正是风险漏报的来源；学习型预测的价值需以"下游风险决策改善"度量，而非预测精度本身。
- 独立 port + sidecar 使 Python/torch 依赖与 Java 主服务解耦，可开关、可降级（sidecar 不可用回退 CV），禁用时链路与现状逐字节一致，保证回归安全。
- CV 基线取末 3 点最小二乘速度，与几何核心 `cv_predict` 同口径——早期弱基线（末 2 点速度）会把增益从 ~20–28% 夸大到 ~40%；诚实基线是结论可信的前提。

#### 明确否决的方向

- 不直接改写 / 替换 `CvPredictionEngine`——CV 保留为默认与降级实现。
- 不改 `CpaTcpaEngine` / `PredictedCpaTcpaCalculator` / 多因子评分语义。
- 不以裸 ADE/FDE 作为版本验收门槛。
- 本版本不做在线增量学习 / 自动再训练 / Transformer 等重模型（见 v1.2 OVERVIEW Non-Goals）。

### ADR-015

学习型预测集成的三项实施决策：特征构造归属 sidecar、原生长 horizon 骨架密化、GRU 预测等级单向提升

Trade-off：ADR-014 定下"独立 port + 推理 sidecar"框架后，step-2 实施仍需在三处做取舍：在线特征构造放 Java 还是 Python；GRU 原生 ~153s 节奏输出如何适配 live 10s 粒度的下游契约；learned 预测改善如何在离散告警等级上兑现而不破坏回归安全。

#### 决策

- **特征构造归属 sidecar**：Java adapter 只维护降采样原始点窗口（~150s 节奏、K=10、基于 `msgTime`）并搬运原始点（msgTime/lat/lon/sog/cog）；6 维特征在 sidecar 侧构造，训练与 serving 共用 `inland_traj/features.py::build_features` 同一代码路径。备选（Java 复刻特征 + 跨语言容差校验）被否决。
- **原生长 horizon + 骨架密化**：不把 GRU 压进现有 120s horizon；flag-on 时保留原生 offset（~+153/306/459s）骨架点、horizon 扩至 ~460s，adapter 以 t=0 当前位置为起点将骨架分段线性密化到 `stepSeconds`（10s）粒度后喂 `PredictedCpaTcpaCalculator`。备选（压 120s 内插值）被否决。
- **GRU 预测等级单向提升**：运行时验收发现预测 CPA 原本只调节连续 `riskScore`、不参与离散 `riskLevel`，learned 纠正的漏报无法在 SSE 告警兑现（integration-gap）。修正为仅当 `predictionSource=GRU` 时，用既有 alarm/warning/caution 阈值对预测 CPA/TCPA 分类并与当前等级取较高者；CV 与 flag-off 路径不可达该分支。

#### 理由

- 跨语言复刻特征（相对坐标、单位缩放、sin/cos 编码）是在线/离线对齐风险最大的环节；同代码路径把风险在源头消灭，对齐验证从"容差校验"降级为常规单测——投影原点差异（离线固定原点 vs 在线窗口末点原点）经 500 真实窗口实测，端到端预测点偏差 p50 0.7m / max 15.3m，比部署效应量（FDE 224.9m、CV-GRU 差距 88.9m）低 1–2 个数量级，固化为 skipif parity 测试。
- GRU 的收益随时域递增（FDE 提升 10.1%/20.4%/28.3%），压进 120s 会把最大收益截掉且前 153s 仅一个骨架点、插值近似直线；密化到 10s 粒度则保证 live 预测 CPA 的离散采样口径与 CV 一致、与离线分段线性评测口径可比。
- 等级提升取 max 且仅 GRU 门控：保证"禁用时逐字节一致"红线，方向上与离线权衡一致（漏报显著下降、误报微升 2.8%→3.2%）；不改写 CPA/TCPA 算法与基础评分，是阈值之上的门控增强。回放验证：同一真实弯道会遇，CV 末帧 `SAFE`（漏报），learned 末帧 `WARNING` 与离线真值一致。

#### 明确否决的方向

- 不在 Java 侧构造模型特征；adapter 不内嵌特征/预测/排序逻辑。
- 不改 `ShipTrajectoryStore`（容量同时喂 CV 的 ROT 回归，动它破坏 flag-off 回归安全）。
- 不允许 learned 预测降低风险等级（单向提升）；不为 CV 路径引入等级提升。
- SSE 协议仅增补 `predicted_trajectory.prediction_type="gru"` 枚举值标识生成器，不新增字段、不改结构。

### ADR-016

Advisory 触发从“场景级当前值判断”改为“按目标的会遇级去重 + 失败有界退避”

Trade-off：旧 `SceneRiskStateTracker` 以“场景最高等级上升，或任一接近中目标 TCPA < 阈值”判断是否触发，`generatingFlag` CAS 只阻止并发生成。TCPA 持续低于阈值时，每轮生成结束都会立即再次触发；模型调用快速失败时触发频率更高。需要在“固定冷却时间”“场景级状态机”“按目标记录会遇状态”之间取舍，并保证风险升级不被去重吞掉。

#### 决策

- **危险判定**：目标风险等级 ≥ `WARNING`，或 `approaching` 且 `tcpaSec < llm.advisory.tcpa-threshold-seconds`。旧逻辑中“场景等级升到 `CAUTION`”的触发不再保留。
- **会遇边界**：按 `targetId` 维护会遇状态；危险持续或安全不足 `encounter-clear-seconds`（默认 30 s）视为同一会遇，目标从上下文消失随船舶过期生命周期移除。
- **何时触发**：同一会遇只在首次进入危险、或风险等级高于上次尝试等级时触发；同一等级已被成功覆盖后不再重复。
- **覆盖语义**：`AdvisoryTriggerPort` 完成回调由 `Runnable` 改为 `Consumer<Set<String>>`，回传实际发布的 `affected_targets`；只有被覆盖的目标记为已处理，未覆盖或失败的目标进入退避。
- **失败退避**：`retry-initial-seconds` 起指数翻倍，封顶 `retry-max-seconds`（默认 30 → 60 → 120 s）；风险升级可越过退避；快照构建异常同样退避。
- **兼容开关**：`llm.advisory.encounter-dedup-enabled=false` 恢复旧触发逻辑。

#### 理由

- 根因是触发依据为“当前值是否越界”而非“状态是否变化”，固定冷却时间只能降低频率，且会延迟风险升级；按目标记录会遇状态能同时压掉重复刷新并保留升级。
- 以发布的 `affected_targets` 记账，避免一条只覆盖部分目标的建议把其余危险目标长期压住。
- 晚到的完成回调按 `Encounter` 对象身份比对，不会改写同一 `targetId` 下新建的会遇。
- 本地对照实验（模拟模型即时返回，同一对遇场景完整一轮）：模型正常时触发次数 265 → 2（首次 `WARNING` 与升级 `ALARM` 各 1 次），模型失败时 265 → 5。模拟响应几乎瞬时，旧逻辑次数高于真实模型；该数字用于验证规则，不代表真实调用量。

#### 明确否决的方向

- 不采用全局固定冷却时间（会延迟升级，且不区分目标）。
- 不在本次处理“生成后复核”“依据变化时撤回”；建议有效期仍为固定 `valid-seconds`，见后续路线。
- 不改 `ADVISORY` SSE payload 结构。

### ADR-017

航标通告接入采用“LLM 只抽取原文串 → 程序换算与逐字校验 → 离线推演航标状态 → 沿计划航线确定性命中”的分层，LLM 不产生坐标、不参与命中判断

Trade-off：长江武汉航道局航标通告为半结构化中文 HTML，坐标为度分秒原文、字间夹空格，同一航标的状态由多条通告按时间累积决定，且撤除、按里程调整、失常等条目不含坐标。需要在“LLM 端到端产出结构化空间约束”与“LLM 只做原文定位、其余由程序确定性完成”之间取舍，并让每条提醒能回溯到原文。

#### 决策

- **抽取边界**：LLM（智谱 `glm-4.5-air`，关闭 thinking，temperature 0）对每个字段只返回 `{value, evidence}`，坐标只返回原文串；度分秒换算、年份推断由程序完成。
- **校验**：每个字段的 evidence 与文本 value 必须在其所属条目原文（去空白后）中逐字存在，动作取值须由依据关键词支持、虚拟标记须与条目原文一致；原文中未被抽取覆盖的条目进入复核；LLM 坐标串换算结果须与正则从同一条目原文独立解析的坐标相差不超过 1 m；坐标落在辖区近似包围盒内；时间不得晚于发布日。任何一项失败的条目只进入待复核，不参与推演；存在可能隐藏状态变更的复核条目（除“区间内无坐标记录”外）时拒绝发布。
- **状态推演离线化**：按“水道 + 名称 + 是否虚拟”识别航标，覆盖区间内全部条目按生效时间应用到状态机（`VALID` / `POSITION_UNVERIFIED` / `MALFUNCTION` / `REMOVED`）；只有 `VALID` 参与空间命中，其余状态不得以旧坐标触发提醒。推演结果 `aton_state.json` 入仓，后端运行时只加载，不调用 LLM。
- **命中确定性**：本船位置投影到计划航线，到有限航段的距离超过偏航限视为偏航；前瞻窗口沿航线剩余航段计算（不做 COG 直线外推），与航标缓冲范围求交，得到沿线距离与 ETA。每个航标每次接近一个 `alert_id`，活动期间以同一 ID 刷新 ETA，驶过 / 偏航 / 换线时清除。

#### 理由

- 坐标与命中是安全相关的确定性事实，LLM 的换算错误或幻觉无法在事后被发现；把 LLM 限制在“原文定位”后，每个上图点都可以由正则基准与原文逐字核对。
- 状态由多条通告累积决定，推演规则需要可测试、可复现；离线推演让同一份快照总是产生同一份状态，并可在单元测试中覆盖撤除、按里程调整、失常、恢复等真实数据尚未触发的分支。
- 武汉演示航线跨越转向点，直线外推会画上岸；沿航线计算与偏航限检查使提醒与“计划”语义一致。
- 实测（2026-09-15～10-23 共 20 条通告、97 个条目）：97 个条目全部通过校验，63 个含坐标条目的 LLM 坐标串与正则基准偏差为 0；8 条通告 43 个条目的人工核对字段正确率 343/344，唯一错误为 `position_text` 在有坐标时未按规则置空。详见 `notice-pipeline/eval/report.md`。

#### 明确否决的方向

- 不让 LLM 直接输出十进制坐标或几何（换算错误不可追溯）。
- 不在后端运行时调用 LLM 或推演状态。
- 不把航标命中交给 advisory agent 或复用 `SceneRiskStateTracker`：提醒状态独立，advisory 触发与去重（ADR-016）不变。
- 不对无坐标的里程 / 地名描述做空间换算；此类条目只更新已收录航标的状态，或进入待复核。

### ADR-018

Advisory 增加到期续发、风险解除撤回与 Agent 失败后的规则备用提示；三者都不改 `ADVISORY` 字段结构，不新增错误码

Trade-off：ADR-016 之后，建议固定有效 `valid-seconds`，同一会遇在已覆盖等级之内不再触发；Agent 失败只发 `ERROR`，随后按 30 → 60 → 120 s 退避重试。武汉完整时间线的场景 05 运行（competition 仓库 `task/03-定题可行性/B1-场景05-建议覆盖与数值一致.md`）中，未覆盖时段来自两处：ALARM 建议到期后会遇仍危险约 130 s；两个目标同时非 SAFE 时 Agent 连续迭代超限。需要在“延长有效期 / 按 TCPA 设有效期”“到期重新生成”之间，以及“失败时只报错”“失败时给出不经模型的提示”之间取舍，并保证评测脚本能区分模型建议与规则提示。

#### 决策

- **到期续发**：`SceneRiskStateTracker` 为每个会遇记录覆盖到期时间（完成回调时刻加 `valid-seconds`）。到期前 `renewal-lead-seconds`（默认 20 s）若会遇仍危险，按当前快照重新触发 Agent；续发失败按 ADR-016 退避，不逐帧重试。续发只在会遇级去重开启时生效。
- **撤回**：会遇因安全满 `encounter-clear-seconds` 或目标消失而移除时，tracker 经 `AdvisoryTriggerPort.onOpenEncountersChanged` 通知仍未结束的会遇集合；`AdvisoryService` 若当前未过期建议的 `affected_targets` 与该集合无交集，发送 `status=WITHDRAWN` 的 `ADVISORY`。续发与撤回共用 `llm.advisory.renewal-enabled`。
- **规则备用提示**：Agent 迭代超限、提供商失败、工具失败、输出校验失败、本船航向校验不通过、执行器拒绝任务时，先照常发送原 `ERROR`，再由 `RuleBasedAdvisoryBuilder` 从触发快照生成 `provider=fallback` 的建议：危险目标的等级、DCPA、TCPA 与会遇类型，以及按本船让路 / 直航角色给出的规则条款级动作，不给具体转角或航速。备用提示不计入 tracker 覆盖，退避重试照常进行，模型成功后以 `supersedes_id` 顶替。开关 `llm.advisory.fallback-enabled`，有效期 `fallback-valid-seconds`（默认 150 s，长于最大重试间隔 120 s）。
- **默认值**：代码默认三项关闭，`application.properties` 开启。基线复现使用 `0640239`，不依赖开关。

#### 理由

- 续发选择重新生成而非延长有效期：建议中的动作（如“右转 30°”）执行后即过时，延长有效期会让过时内容继续展示。按 TCPA 设有效期仍需在到期时处理同一问题。
- 撤回沿用会遇结束的判定（含 30 s 去抖），不引入第二套“风险解除”规则；风险等级在阈值附近逐帧往返（TODO“风险等级阈值滞回”）时不会反复撤回。
- 备用提示只用快照事实与条款，避免把未经工具评估的机动数值当作建议发布；不计入覆盖，保证模型恢复后仍会给出完整建议。
- 撤回以 `ADVISORY` 事件、`valid_until=timestamp` 表达，场景 05 统计脚本无需修改即可把它当作“顶替”截断旧建议，且撤回事件本身不计覆盖；备用提示以 `provider=fallback` 区分，对比表可单列其覆盖时长。

#### 明确否决的方向

- 不在 Agent 生成前先发规则提示（会让每次触发都先出现一条低质量建议）；若实测首条覆盖超过 30 s 再评估。
- 不新增错误码或 SSE 事件类型；不改 `ADVISORY` 字段结构。
- 不为旧触发逻辑（`encounter-dedup-enabled=false`）实现续发与撤回。
- 不处理“生成后复核”与航速、CPA 等其余数值的一致性校验（TODO 中保留）。

---

## 二、Review Findings

- `ADR-005 / 连接状态建模`：`ERROR` SSE 事件属于业务错误而非传输断线；实现上由前端 `riskSseService` 与 `useRiskStore` 将 `lastError` 与 `riskConnectionState` 分离，并为 chat WebSocket 增加独立 `chatConnectionState`，避免一次 LLM 超时导致面板误判离线。
- `ADR-005 / SSE 重连语义`：SSE 真实断线必须由 `EventSource.onopen` / `onerror` 驱动连接状态；实现上将在线状态切换收口到 `riskSseService`，保证断线与恢复均可被感知。
- `ADR-005 / 传输边界收口`：业务 pipeline 不直接依赖 SSE 细节；实现上由 `RiskStreamPublisher` 作为唯一发送入口，替代 `ShipDispatcher` 直接操作 `SseEventFactory` / `SseEmitterRegistry`。
- `ADR-005 / 包结构语义对齐`：协议拆分后，SSE 与 WebSocket 相关实现继续塞在 `websocket` 包内会导致语义失真；实现上将传输层统一更名为 `transport`，并拆分为 `protocol`、`chat`、`risk` 子包，保证包结构与协议职责一致。
- `ADR-005 / 标识语义分离`：SSE 原生 `id:` 必须承载递增 `sequence_id`，而非业务 `event_id`；实现上统一由 `RiskStreamPublisher` 分配 `sequence_id`，`event_id` 仅保留在 payload 中用于去重与追踪。
- `ADR-005 / 异步解释解耦`：风险快照与解释事件拆分后，发送路径不应重复 build / broadcast；实现上将风险与解释事件统一收归 `RiskStreamPublisher`，避免双发与调用方持有传输层依赖。
- `ADR-005 / 协议分层命名`：校验器命名与包位置需要反映真实职责；实现上将 `ChatRequestValidator` 更正为 `ChatPayloadValidator`，并迁移至业务服务相关校验层，避免 transport 与 payload 语义混淆。
- `ADR-004 / 语音交互模式`：`preview` 与 `direct` 属于不同交互语义；实现上前端 `useAiCenterStore` 将 preview 结果仅回填输入框，`direct` 模式则在收到 transcript 后原位更新语音消息，避免聊天历史污染与重复消息。
- `ADR-006 / current-state commit`：实时风险帧与 latest-only `RiskContextHolder` 的一致性必须由同一服务端发布序列保证；实现上保留 `RiskStreamPublisher.beforePublish -> RiskAssessmentCompletedEvent -> LlmRiskEventListener` 的轻量同步提交链，不采用异步 listener 并行消费。
- `ADR-006 / 风险快照一致性`：`RiskContextHolder` 的最新上下文与前端最终收到的 `RISK_UPDATE` 存在乱序风险。根因不是计算错误，而是 `holder update -> SSE async publish` 缺少统一版本语义。处理决策：已在 `llm-enhancement-step-final` 修复，通过事件边界收口时一并补齐了快照版本一致性约束。
- `ADR-004 / 播报节流 key 必须与去重 key 解耦`：去重（"这段文本播过了吗"）与限流（"同一目标距上次播报是否超过间隔"）使用不同粒度的 key，不能合并。`message_id = llm-explanation::{targetId}::{eventId}`，每条 SSE EXPLANATION 的 `eventId` 由后端唯一生成，以此为限流 key 导致 `lastSpokenAt[message_id]` 永远为 0，`WARNING_SPEECH_INTERVAL_MS`（15 s）节流完全失效，每条解释均被立即播报。修复过程经历两次迭代：第一次以裸 `target_id` 为限流 key，节流本身正确，但 `resetConversation()` 仅保留 `llm-explanation::` 前缀的 key，裸 ID 在对话重置后全部丢失，导致重置后同目标可立即重新播报的回归。**最终 Fix**：限流 key 改为 `event.conversation_id`（即 `buildLlmConversationKey(targetId)` = `llm-explanation::{targetId}`），该 key 天然携带正确前缀，跨对话重置保留；`markMessageSpoken` 后额外以 `event.conversation_id` 写入 `lastSpokenAt`，使下一条同目标解释命中限流。三类 key 最终分工：去重用 `message_id`（含 eventId，一次性）；限流用 `conversation_id`（按目标，跨重置保留）；聊天回复去重用 `event_id`（随会话清空，正确）。
- `ADR-004 / 播报跳过路径的终态语义`：事件驱动处理器中，"跳过"不等于"忽略"——跳过路径须明确选择终态：永久丢弃或限流抑制，二者不可混淆。`useAiSpeechBroadcast` 在 TTS 忙时对非 ALARM 解释执行 `return`，不记录任何状态，导致该解释在 TTS 空闲后的下一次无关触发时意外重播（zombie speech）。第一次修复在跳过处调用 `markMessageSpoken(event.message_id, event.text)`，引入新回归：`spokenMessages[message_id]` 被写入，后续去重命中，该警告被永久压制、永不播报。**最终 Fix**：跳过时调用 `markMessageSpoken(event.conversation_id, event.text)`——此调用写 `lastSpokenAt[conversation_id]`（限流 15 s 生效），同时写 `spokenMessages[conversation_id]`（去重只查 `spokenMessages[message_id]`，不命中，无害）；`spokenMessages[message_id]` 不被写入，15 s 后若 TTS 空闲且后端未发新解释，旧解释仍可播出一次，属于受节流约束的有界重播而非 zombie。
- `ADR-004 / MediaRecorder.stop() 同步置态但 onstop 异步触发的竞态`：W3C 规范规定 `stop()` 同步将 `state` 置为 `'inactive'`，但 `onstop` 异步触发。若 `stopRecording()` 后立即调用 `startRecording()`，`state !== 'inactive'` 保护已失效，新 session 得以启动并清空 `this.chunks`；旧 `onstop` 之后触发，读到空 chunks 生成 0 字节 Blob，再调用 `this.cleanup()` 销毁新 session 的 recorder。**Fix**：`VoiceRecorderService` 增加 `private sessionId = 0` 字段；`startRecording()` 首部递增 `this.sessionId`；`stopRecording()` 时捕获 `const capturedChunks = this.chunks` 和 `const sessionAtStop = this.sessionId`，在 `onstop` 内先检查 `this.sessionId !== sessionAtStop`，不匹配则直接返回，不调用 `cleanup()` 也不 resolve；否则以 `capturedChunks` 而非 `this.chunks` 构建 Blob。
- `RiskAssessmentEngine / TCPA 边界与 eps 语义`：`classifyRisk` 对 `tcpaSec` 使用 `> 0` 判断，导致 `TCPA == 0`（船只正处于最近会遇点）时因浮点边界问题从最高风险瞬间误降为 SAFE。朴素修法 `>= 0` 仍不足：`buildTargetAssessment` 原先对负 TCPA 做 `Math.max(..., 0)` 截断，截断后无法区分”恰在 CPA”与”已过 CPA 正在远离”。第一轮 Fix 引入 `TCPA_CPA_EPS_SEC = 1.0`，`classifyRisk` 改为 `tcpaSec >= -TCPA_CPA_EPS_SEC`，但随即暴露两个后续问题：（1）`CpaTcpaEngine` 在相对速度近零（平行航行）时以 `tcpa=0` 作为 sentinel，与”真实 TCPA=0 = 恰在 CPA”无法区分——`>= -eps` 会把平行航行的近距船误判为 ALARM；（2）`approaching` 字段在 `RiskAssessmentEngine` 中用 `>` 而 `classifyRisk` 用 `>=`，导致 `-TCPA_CPA_EPS_SEC` 恰好边界处”风险 ALARM 但 approaching=false”的矛盾；（3）`RiskVisualizationAssembler` / `LlmRiskContextAssembler` 直接读 `CpaTcpaResult.isApproaching()`（`tcpa > 0`），绕过了 eps 后处理，UI 可能出现无 `graphic_cpa_line` 但风险等级 ALARM 的不一致，LLM prompt 可能与风险等级矛盾。**最终 Fix**：`CpaTcpaResult` 增加 `@Builder.Default boolean cpaValid = true`；`CpaTcpaEngine` 在 `vel2 < MIN_RELATIVE_SPEED_MS` 时 early-return 并设 `cpaValid=false`；`RiskAssessmentEngine` 对 `!cpaValid` 提前返回 SAFE；`approaching` 字段边界统一改为 `rawTcpaSec >= -TCPA_CPA_EPS_SEC`（与 `classifyRisk` 一致）；`RiskVisualizationAssembler.buildGraphicCpaLine` 和 `LlmRiskContextAssembler` 均改为读 `TargetRiskAssessment.isApproaching()`，以后处理结果为唯一权威来源，不再依赖原始引擎输出。
- `LLM timeout 取消语义`：`CompletableFuture.orTimeout(...)` 只约束 future 在逻辑层面超时，不等同于底层 HTTP 连接被可靠中止。原始代码中 `LlmChatService` / `VoiceChatService` 未保存 future 引用，超时时无法调用 `cancel(true)`，而 `LlmExplanationService` 已做此处理。初版 review 将此归因为”线程池 starvation”，但 executor 为 virtual-thread-per-task，不存在 platform thread 耗尽风险，结论过度。**Fix**（有限改进）：两处改为先取引用再 `.orTimeout()`，超时时调用 `future.cancel(true)` 发送中断信号，与 `LlmExplanationService` 对齐。根本修复需在 provider/client 层显式配置 connect/read timeout，或改用可中断的 HTTP client 封装；Gemini / Zhipu SDK 当前不暴露该配置，留为后续技术债。
- `ZhipuLlmClient / 推理模型正文为空`：切换到带推理能力的智谱模型后，部分响应把工具调用意图写在 `reasoning_content` 中，`content` 为空且无 `tool_calls`，agent loop 只能以 “Zhipu response contains no text” 失败，advisory 随之进入失败路径。**Fix**：请求统一设置 `thinking.type=disabled`，让模型以标准 `tool_calls` / 正文返回；空响应时记录 `requestId`、`finish_reason`、`reasoning` 长度、`tool_calls` 数量与 usage，便于区分模型侧空回与解析问题。默认模型同时调整为 `glm-4.5-air`，三类任务统一走智谱；`llm.zhipu.base-url` 可覆盖接口地址。
- `AIS 重复报文与 ghost ship`：相同 `msgTime` 导致目标长期存活的问题，更适合归类为来源侧重复投递 / 新鲜度问题，而不是 engine 核心 bug。处理决策：已纳入 `ENGINE_ENHANCEMENT_PLAN.md` Step 5A，不再在此作为独立 bug 追踪。
- `useRiskStore / droppedTargetNotices 替换而非累积`：`setRiskUpdate` 中 `droppedTargetNotices` 以 `state.selectedTargetIds.filter(id => !targetIds.has(id))` 计算当帧新增丢失目标，当结果非空时整体替换旧值。若两个相邻 RISK_UPDATE 帧分别丢失目标 A、B，帧 1 写入 `['A']`，帧 2 计算得 `['B']`（此时 `selectedTargetIds` 已不含 A），整体覆盖，A 的掉线提示在用户看到前即消失。**Fix**：改为 `[...new Set([...state.droppedTargetNotices, ...droppedTargetNotices])]`，累积语义，由 `clearDroppedTargetNotices` 统一清空。
- `RiskExplanationPanel / WebSocket 断连静默吞字`：`handleSendChat` 未检查 `sendTextMessage` 的返回值。WS 断连时 `chatWsService.send()` 返回 null，`sendTextMessage` 返回 false 并提前退出（不清空输入框、不添加气泡）；调用方忽略返回值，用户点击发送后界面无任何变化，无法判断是卡顿还是已发出。**Fix**：检查返回值，返回 false 时向 `ChatComposer` 传入 `sendError` prop，复用现有状态行展示 3 s 短暂提示，与 `voiceError` 模式一致。
- `ADR-005 / 解释文本注入路径`：解释卡片需要将 LLM 已生成的解释文本纳入后续 chat 上下文时，有两条路径：（A）前端在点击卡片时主动将解释文本填入输入框，作为新消息内容的一部分发送；（B）后端在 `selected_target_ids` 注入风险数据时，若目标存在 explanation 缓存，一并附入 LLM context。路径 A 在前端引入新的 UI 元素（"询问 AI"入口）和新的 mental model 分裂（选中目标 vs 选中解释），且解释文本会出现在用户可见的消息气泡中，语义混杂。路径 B 复用现有 `selected_target_ids` 协议，用户心智模型统一（选中目标 = AI 看到该目标的全部可用信息），解释文本在后端隐式注入，不污染消息列表；后端现已通过 `ExplanationCache` 维护最近有效 explanation，扩展注入逻辑代价可控。**决策**：采用路径 B，不引入新 UI 元素，也不拆分 selectTarget / selectExplanation 两套交互。后端 `RiskContextFormatter`（或上下文注入层）在格式化选中目标时检查该目标最近的 explanation，存在则追加；不影响未选中目标的行为。
- `ADR-005 / 解释事件统一准入`：解释文本同时服务于前端 `EXPLANATION` SSE 展示与后端 chat context 注入。若只对缓存写入做“目标仍被追踪 / 仍非 SAFE”校验，而继续无条件向前端发布晚到解释，会形成跨层语义分裂：前端仍显示解释，但后端已拒绝将其视为当前可用上下文。根因是 explanation 的“可见性”和“可注入性”被拆成了两套准入规则。**Fix**：收口为单一准入门槛：新解释抵达时统一校验“目标当前仍被追踪且仍非 SAFE”，只有通过后才同时发布 `EXPLANATION` SSE 并写入 `ExplanationCache`；否则整体丢弃。`RiskContextFormatter` 中的 SAFE 判断仅保留为防御性兜底，而不是主判定路径。
