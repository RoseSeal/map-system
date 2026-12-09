# Advisory 到期续发、撤回与规则备用提示：实施说明

> 文档状态：active
> 最后更新：2026-12-09
> 设计决策：[ADR-018](../ADR_AND_REVIEW_FINDINGS.md#adr-018)；协议：[`EVENT_SCHEMA.md`](../EVENT_SCHEMA.md) §4.7
> 读者：在 CodeArts 码道中实现本功能的智能体与开发者。本文给出契约、分步实施与验收方法；验收测试已写好，实现以让它们通过为准。

---

## 0. 工作约定

1. 按 §7 的步骤顺序实施，每步结束时运行该步列出的测试，全部通过后再进入下一步。每步可作为一次码道会话。
2. **不要修改以下验收测试文件**。若认为某条测试本身有误，停下并说明理由（引用测试行号与本文条款），由设计方修正：
   - `backend/map-service/src/test/java/com/whut/map/map_service/llm/agent/trigger/AdvisoryRenewalTest.java`
   - `backend/map-service/src/test/java/com/whut/map/map_service/llm/agent/advisory/RuleBasedAdvisoryBuilderTest.java`
   - `backend/map-service/src/test/java/com/whut/map/map_service/llm/agent/advisory/AdvisoryFallbackAndWithdrawalTest.java`
   - `frontend/src/store/useRiskStore.test.ts` 中标注“撤回契约”的 3 条
   - `frontend/src/components/Dashboard/AdvisoryCard.test.tsx` 中标注“规则备用提示标识”的 2 条
3. 已有测试一律不改，且必须继续通过。代码默认值保持三项机制关闭（§6），正是为了不改变已有测试的前提。
4. 只改 §7 各步列出的文件。不改评测脚本、不改 `ADVISORY` 字段结构、不新增错误码、不新增 SSE 事件类型。
5. 日志文本按 §6 逐字实现：场景 05 的统计脚本按日志前缀解析运行结果，措辞变化会让统计出错。
6. 提交信息沿用仓库风格（如 `feat(advisory): ...`），每步一个提交。码道会话记录与截图按竞赛仓库的码道使用标准留存。

## 1. 背景

- 现状：建议固定有效 `llm.advisory.valid-seconds`（默认 120 s）；`SceneRiskStateTracker` 对同一会遇在已覆盖等级之内不再触发（ADR-016）；Agent 失败只发 `ERROR`，随后按 30 → 60 → 120 s 退避重试。
- 实测缺口（competition 仓库场景 05 卡）：ALARM 建议到期后会遇仍危险约 130 s 无建议；两个目标同时非 SAFE 时 Agent 连续迭代超限，每次失败约 7 s 后结束，期间及退避期内无建议。
- 本说明实现两项机制：**到期续发或撤回**、**规则备用提示**。

## 2. 到期续发与撤回通知（`SceneRiskStateTracker`）

只改会遇级去重路径（`encounter-dedup-enabled=true`）；`legacyUpdate` 不变。

### 2.1 续发

- `Encounter` 增加覆盖到期时间 `coveredUntil`（毫秒）。
- `complete(...)` 中目标被覆盖时：在原有逻辑之外，令 `coveredUntil = now + valid-seconds × 1000`（`now` 为完成回调时刻 `clock.millis()`）。
- 定义 `renewalDue(state, now)`：`renewal-enabled` 为真，且 `state.covered != null`，且 `now >= coveredUntil − renewal-lead-seconds × 1000`。
- `isEligible(state, now)`：在 `!state.dangerous` 返回 false 之后、原有判断之外，增加一条：`renewalDue(state, now) && now >= state.retryAt` 时返回 true。
  - 已不危险的会遇不续发（被 `dangerous` 判断挡住）。
  - 覆盖等级高于当前等级（如 ALARM 已覆盖、现为 WARNING）时照常续发。
- `complete(...)` 中目标未被覆盖时：原条件 `state.covered == null || 尝试等级 > state.covered` 扩展为“或 `renewalDue(state, now)`”，满足则 `scheduleRetry`。续发失败因此走 ADR-016 退避，不逐帧重试。
- 续发沿用现有的 `generatingFlag` 互斥、快照冻结与 `Attempt` 记账，不另开通道。
- 触发日志：若本次触发中每个入选会遇都只因续发而入选（按 ADR-016 原规则不会入选），在原日志末尾追加 ` reason=RENEWAL`：

  ```
  Advisory triggered: dedup=true targets=[900002222] snapshot=1234 reason=RENEWAL
  ```

  前半部分格式不得改变。

### 2.2 撤回通知

- `AdvisoryTriggerPort` 增加默认方法（保持函数式接口，已有 lambda 实现不受影响）：

  ```java
  default void onOpenEncountersChanged(Set<String> openTargetIds) {
  }
  ```

- `onSceneUpdate` 的去重路径中，`updateEncounters(...)` 之后、`generatingFlag` 判断之前：若 `renewal-enabled` 为真，且本次更新有会遇被移除（安全满 `encounter-clear-seconds`，或目标从上下文消失），则以 `Set.copyOf(encounters.keySet())` 调用 `onOpenEncountersChanged`。
  - 无移除时不调用；生成进行中也要调用。
  - 端口不可用（`getIfAvailable()` 为 null）时跳过；端口抛出的异常捕获并记 `warn`，不影响触发逻辑。

## 3. 规则备用提示生成器（新类 `RuleBasedAdvisoryBuilder`）

位置：`llm/agent/advisory/RuleBasedAdvisoryBuilder.java`。无状态工具类，签名：

```java
public final class RuleBasedAdvisoryBuilder {
    public static Optional<AdvisoryOutputParser.ParsedAdvisory> build(
            AgentSnapshot snapshot, int tcpaThresholdSeconds, String cause);
}
```

### 3.1 选目标

- `snapshot.riskContext()` 或其 `targets` 为 null 时返回 `Optional.empty()`。
- 危险目标与 tracker 判定一致：风险等级 ≥ `WARNING`；或 `approaching` 为真且 `tcpaSec < tcpaThresholdSeconds`（严格小于）。等级为 null 按 `SAFE`。
- 无危险目标时返回 `Optional.empty()`。
- 排序：等级降序，再按 `tcpaSec` 升序，再按 `targetId` 升序。排序后的 ID 列表即 `affectedTargets`；第一个为**主目标**，决定动作。

### 3.2 本船角色

复用 `EncounterRoleResolver` 的判定：以主目标的 `encounterType` 与 `relativeBearingDeg` 构造 `EncounterClassificationResult` 后调用 `resolve`。`encounterType` 为 null，或为 `CROSSING` 而 `relativeBearingDeg` 为 null 时，角色按 `UNKNOWN`。

### 3.3 动作

`recommendedAction` 的 `type` 与 `description` 按角色取值。`description` 必须包含主目标 ID 与下表“必含”文字；措辞可调整，但不得出现任何航向、转角、航速数值。

| 主目标情形 | `type` | `description` 必含 | 参考措辞 |
|---|---|---|---|
| `MUTUAL_ACTION`（对遇） | `COURSE_CHANGE` | `第14条`、`右` | 与目标 {id} 对遇。依据 COLREGS 第14条，两船应各自向右转向，从他船左舷通过。具体幅度由驾驶员判断。 |
| `GIVE_WAY`（交叉，目标在右舷） | `COURSE_CHANGE` | `第15`、`第16条`、`让路` | 目标 {id} 在本船右舷交叉相遇，本船为让路船。依据 COLREGS 第15、16条，应及早采取大幅度行动，宽裕让清，避免横越他船前方。具体操纵由驾驶员判断。 |
| `STAND_ON` 且会遇类型为 `CROSSING` | `MAINTAIN_COURSE` | `第17条`、`直航` | 目标 {id} 在本船左舷交叉相遇，本船为直航船。依据 COLREGS 第17条，保向保速，密切注意他船行动；他船未采取适当行动时，本船可独自采取操纵行动。 |
| `STAND_ON` 且会遇类型为 `OVERTAKING` | `MAINTAIN_COURSE` | `第13条`、`追越` | 目标 {id} 正在追越本船。依据 COLREGS 第13、17条，追越船应给被追越船让路，本船保向保速并密切注意其动态。 |
| 其余（`UNKNOWN` 等） | `MONITOR` | `第5条`、`第6条` | 目标 {id} 会遇态势无法判定。依据 COLREGS 第5、6、7条，加强瞭望，以安全航速行驶，持续判断碰撞危险。 |

- 主目标为 `ALARM` 且 `type` 为 `MAINTAIN_COURSE` 时，在描述末尾追加含 `第17条(b)` 的一句，例如：“如碰撞已不能单凭他船行动避免，依据第17条(b)款采取最有助于避碰的行动。”
- `urgency` 按主目标等级：`ALARM` → `IMMEDIATE`，`WARNING` → `HIGH`，其余 → `MEDIUM`。

### 3.4 摘要与依据

- `summary` 以 `规则备用提示` 开头，说明智能建议本次未能生成、以下内容由风险快照与避碰规则给出且未经工具评估、驾驶员自行判断，并写明危险目标数与最高等级。不得包含 `cause` 以外的内部细节，不得包含航向数值。
- `evidenceItems`：每个危险目标一条（顺序同 `affectedTargets`），最后追加一条触发原因：

  ```
  [source: risk_snapshot] 目标 {id}：风险等级 {LEVEL}，DCPA {dcpa,保留 2 位小数} nm，TCPA {tcpa,取整} s，会遇类型 {TYPE 或 未知}[，相对方位 {bearing,取整}°]
  [source: rule_fallback] 触发原因：{cause}
  ```

  数值格式化使用 `Locale.ROOT`。`相对方位` 仅在 `relativeBearingDeg` 非 null 时输出。
- 任何文本都不得匹配场景 05 统计脚本的航向正则 `(?:航向|COG|cog)\s*[(（]?\s*(?:从|为|是|[=:：])?\s*\d`，也必须通过 `AdvisoryCogValidator`。“保向保速”“保持航向航速”这类不带数值的写法可以使用。

## 4. `AdvisoryService`

### 4.1 当前建议

- 增加一个 `AtomicReference`，保存最近一条已发送的 `ACTIVE` 建议（模型或备用）的 payload。模型建议与备用提示发布时都更新它，并照旧更新 `lastAdvisoryId`（备用提示同样进入 `supersedes_id` 链）。

### 4.2 规则备用提示

- 开关：`llm.advisory.fallback-enabled`。关闭时行为与现状完全一致。
- 触发路径与 `cause`。每条路径**先**按现状发送 `ERROR`（无 `ERROR` 的路径保持无），**再**调用备用发布：

  | 路径 | 现有 `ERROR` | `cause` |
  |---|---|---|
  | `Completed` 但 `toolCallCount == 0`、解析为 null、水文来源不符、历史案例来源不符 | `ADVISORY_SCHEMA_FAILED` | `ADVISORY_SCHEMA_FAILED` |
  | 本船航向校验不通过 | `ADVISORY_COG_MISMATCH` | `ADVISORY_COG_MISMATCH` |
  | `MaxIterationsExceeded` | `ADVISORY_MAX_ITERATIONS_EXCEEDED` | `ADVISORY_MAX_ITERATIONS_EXCEEDED` |
  | `ProviderFailed` | `failed.errorCode()` | `failed.errorCode()` |
  | `ToolFailed` | `LLM_REQUEST_FAILED` | `LLM_REQUEST_FAILED` |
  | `onAdvisoryTrigger` 中执行器抛 `RejectedExecutionException` | 无 | `ADVISORY_EXECUTOR_REJECTED`（在调用线程同步发布，再回调空集合） |
  | `generate` 中的意外异常 | 无 | `ADVISORY_INTERNAL_ERROR`（备用发布本身再抛异常时只记日志） |

  快照版本滞后丢弃的路径**不**发备用提示。
- 备用发布：
  1. `RuleBasedAdvisoryBuilder.build(触发快照, tcpa-threshold-seconds, cause)`；为空则不发。
  2. 用 `AdvisoryCogValidator.validate(快照, parsed)` 自检；不通过则记 `warn` 并不发。
  3. 组装 payload：与模型建议相同的字段来源（`riskObjectId`、`snapshotVersion`、`scope=SCENE`、`status=ACTIVE`、`riskLevel` 取快照最高等级、`supersedesId` 取上一条 ID），`provider="fallback"`，`timestamp=now`，`validUntil=now + fallback-valid-seconds`（同一个 `now`）。
  4. 记日志（§6），发布，更新 §4.1 的当前建议。
- 完成回调回传的覆盖集合保持为空：备用提示不计入 tracker 覆盖，退避重试照常进行，模型成功后以 `supersedes_id` 顶替备用提示。

### 4.3 撤回

- `AdvisoryService` 覆盖 `onOpenEncountersChanged(Set<String> openTargetIds)`：
  1. `renewal-enabled` 为假，或当前建议为空：返回。
  2. 当前建议已过期（`now` 不早于其 `valid_until`）：返回，不发撤回。
  3. 当前建议的 `affected_targets` 与 `openTargetIds` 有交集：返回。
  4. 以 compare-and-set 清空当前建议（防止并发重复撤回），并把 `lastAdvisoryId` 置为 null（撤回后下一条建议的 `supersedes_id` 为 null）。
  5. 发送撤回事件并记日志（§6）。撤回 payload：`advisoryId` 为被撤回建议 ID；`status=WITHDRAWN`；`supersedesId=null`；`timestamp=now`，`validUntil` 与 `timestamp` 为同一字符串；`affectedTargets`、`provider`、`snapshotVersion`、`riskObjectId`、`riskLevel`、`scope` 沿用被撤回建议；`summary` 以 `建议已撤回` 开头，如“建议已撤回：相关目标风险已解除。”；`recommendedAction` 为 `MONITOR` / `LOW`，描述如“原建议已撤回，保持正规瞭望。”；`evidenceItems` 为空列表；新 `eventId`。

## 5. 前端

- `frontend/src/types/schema.d.ts`：`AdvisoryStatus` 增加 `'WITHDRAWN'`。
- `frontend/src/store/useRiskStore.ts` 的 `upsertAdvisory`：在“同 ID 重复忽略”判断**之前**处理 `payload.status === 'WITHDRAWN'`：若当前 active 的 `advisory_id` 等于它，则把当前 active 以 `{ ...prev, status: 'WITHDRAWN' }` 追加到归档并把 active 置为 null（归档保留原建议内容，不用撤回 payload 覆盖）；否则原样返回 state。
- `frontend/src/components/Dashboard/AdvisoryCard.tsx`：`advisory.provider === 'fallback'` 时在卡片头部显示一个文本恰为 `规则备用提示` 的标签，样式与现有风险等级标签一致即可；其余 provider 不显示。

## 6. 配置与日志

### 6.1 配置

`LlmProperties.Advisory` 新增字段（代码默认值如下，三项机制默认关闭）：

| 字段 | 默认 | 说明 |
|---|---|---|
| `renewalEnabled` | `false` | 到期续发与撤回 |
| `renewalLeadSeconds` | `20` | 到期前多少秒开始续发 |
| `fallbackEnabled` | `false` | 规则备用提示 |
| `fallbackValidSeconds` | `150` | 备用提示有效期，长于 `retry-max-seconds` |

`backend/map-service/src/main/resources/application.properties` 在 `llm.advisory.retry-max-seconds` 之后加入：

```properties
# Advisory renewal before expiry, withdrawal after risk clears, rule-based fallback on agent failure (ADR-018)
llm.advisory.renewal-enabled=true
llm.advisory.renewal-lead-seconds=20
llm.advisory.fallback-enabled=true
llm.advisory.fallback-valid-seconds=150
```

### 6.2 日志（逐字）

| 时机 | 级别 | 文本 |
|---|---|---|
| 续发触发 | INFO | 原 `Advisory triggered: dedup=true targets={} snapshot={}` 末尾追加 ` reason=RENEWAL`（§2.1） |
| 备用提示发布 | INFO | `Advisory fallback issued: id={} cause={} targets={}` |
| 备用提示未发（无危险目标或自检不通过） | INFO / WARN | `Advisory fallback skipped: cause={} reason={}` |
| 撤回 | INFO | `Advisory withdrawn: id={} reason=RISK_CLEARED` |

不得在以上新日志中出现 `Advisory published`、`exceeded max iterations`、`Advisory discarded`、`Advisory generation failed` 这四个片段：统计脚本用它们判定每次触发的结果。

### 6.3 对场景 05 评测的影响

- 撤回事件的 `valid_until` 等于 `timestamp`，统计脚本把它当作顶替旧建议的下一条建议，覆盖窗口为零，因此无需修改脚本即可正确截断。
- 备用提示会被统计为覆盖。对比表另列“其中规则备用覆盖”，按 SSE 中 `provider == "fallback"` 区分（competition 仓库 `s05_compare.py`，不在本仓库实施范围）。
- 续发会增加触发次数与模型调用量；迭代超限次数（预期 2）不因本功能改变。

## 7. 分步实施

所有命令在仓库根目录执行。后端测试命令中的 `-Dsurefire.failIfNoSpecifiedTests=false` 用于按类名筛选。

### Step 1：契约（使全部测试可编译）

- 改动：
  - `LlmProperties.Advisory` 增加 §6.1 四个字段。
  - `AdvisoryStatus` 增加 `WITHDRAWN`。
  - `AdvisoryTriggerPort` 增加 §2.2 默认方法。
  - 新建 `RuleBasedAdvisoryBuilder`，暂时只有 §3 的签名并返回 `Optional.empty()`。
  - `AdvisoryService` 覆盖 `onOpenEncountersChanged`，暂时为空实现。
  - `schema.d.ts` 的 `AdvisoryStatus` 增加 `'WITHDRAWN'`。
- 验收：后端测试可编译；已有测试全部通过；`AdvisoryRenewalTest.codeDefaultsKeepMechanismsOff` 通过，其余新增测试失败属预期。

  ```bash
  cd backend/map-service && mvn -B test -Dtest='EncounterDedupTest,SceneRiskStateTrackerTest,AdvisoryServiceTest,AdvisoryCogValidatorTest' -Dsurefire.failIfNoSpecifiedTests=false
  ```

### Step 2：续发与撤回通知

- 改动：`SceneRiskStateTracker`（§2）。
- 验收：

  ```bash
  cd backend/map-service && mvn -B test -Dtest='AdvisoryRenewalTest,EncounterDedupTest,SceneRiskStateTrackerTest' -Dsurefire.failIfNoSpecifiedTests=false
  ```

### Step 3：规则备用提示生成器

- 改动：`RuleBasedAdvisoryBuilder`（§3）。
- 验收：

  ```bash
  cd backend/map-service && mvn -B test -Dtest='RuleBasedAdvisoryBuilderTest' -Dsurefire.failIfNoSpecifiedTests=false
  ```

### Step 4：AdvisoryService 备用发布与撤回

- 改动：`AdvisoryService`（§4）。
- 验收：

  ```bash
  cd backend/map-service && mvn -B test -Dtest='AdvisoryFallbackAndWithdrawalTest,AdvisoryServiceTest,RuleBasedAdvisoryBuilderTest' -Dsurefire.failIfNoSpecifiedTests=false
  ```

### Step 5：前端

- 改动：`useRiskStore.ts`、`AdvisoryCard.tsx`（§5）。
- 验收：

  ```bash
  cd frontend && npx vitest run src/store/useRiskStore.test.ts src/components/Dashboard/AdvisoryCard.test.tsx && npm run build && npm run lint
  ```

### Step 6：开启配置与全量回归

- 改动：`application.properties`（§6.1）。
- 验收：后端全量（不含需要 PostGIS 的 `MapServiceApplicationTests`）与前端全量通过：

  ```bash
  cd backend/map-service && mvn -B test -Dtest='!MapServiceApplicationTests' -Dsurefire.failIfNoSpecifiedTests=false
  cd frontend && npm test && npm run build && npm run lint
  ```

## 8. 完成后的交付

- 每步一个提交，推送到同一分支；`ARCHITECTURE.md` 链路 D 的描述由设计方在审查时补。
- 交付说明列出：各步提交号、码道会话与截图位置、测试命令与结果、与本文不一致之处及理由。
- 场景 05 完整机制组在本机运行：使用 `application.properties` 默认值（三项机制开启、`max-iterations=10`），其余条件与基线相同。
