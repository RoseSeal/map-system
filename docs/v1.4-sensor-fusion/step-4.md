# Step 4 — 场景 05 闭环与真值验收

> upstream: [OVERVIEW.md](OVERVIEW.md) §Version-Level Definition of Done  
> prerequisite: [step-3](step-3.md)  
> target: 2026-12-07  
> status: draft

## 1. 输入与运行矩阵

后端与模拟器分别记录精确 SHA。若在独立工作区启动模拟器，确认两边的武汉路线文件 SHA256 一致，broker 与 topic 一致。基线为 `4a25ef0`，契约快测可用 `c8241ae`。最终闭环用黄思敏修正版并保存其 SHA，显式设置 `fusion.own-ship-suppression.enabled=false`。仅在用含本船观测的旧数据做后端诊断时开启该开关，并记录旧版 SHA 和过滤结果。单次运行使用空状态的后端和独立输出目录。

| 运行 | 输入 | 判定 |
| --- | --- | --- |
| 契约快测 | 60 tick、1 s、固定 11 月 26 日 epoch、seed 42、关闭 `900002222` | 核对六字段、UTC、两条实际接收源和 AIS=0。保持交付参数可复现。 |
| AIS 对照 | 完整场景 05，三船 AIS 开启、仅发送 AIS | 同一输入比较 `4a25ef0`、本分支开关关闭及开启但无传感器流。自动化测试对照固定输入状态与帧序列，现场核对订阅、会遇与风险。以本分支 Fusion 关闭的完整运行计算时长比例的分母，并保存其真值、SSE 和风险帧审计。 |
| 融合单场景 | 完整场景 05，从 0 s 起，修正版三路发送，`900002222` 全程 AIS 关闭，本船半径抑制关闭 | 同一匿名 ID 连续至少 3 个不同观测 tick 达到 WARNING 或 ALARM。本船误建轨为 0 条。核对关联指标、ID、两路原始记录和 Agent 替身测试，汇报高风险时长比例。 |
| 两目标接近 | 黄思敏在 12 月 7 日前交付的近距场景，固定输入 SHA、种子与路线，本船半径抑制关闭 | 用 20 m 歧义门限验证隔离与后续续接，报告隔离次数、串号次数与 ID 切换次数。场景 05 两艘目标船最近约 260 m，因此单独执行此用例。 |

现场用 MQTT QoS 0 独立订阅记录收到的消息，启动 SSE 采集后再发布。全程运行自然结束包含尾段，由 manifest 和真值检查完整性。建议准备 MQTT、PostGIS 和 Java 21，按 [演示环境配置](../demo/MAP_SYSTEM_DEMO_SCRIPT.md) 初始化数据库。Windows 可把 `mvn` 换为 `mvnw.cmd`。

## 2. 复现命令

以下为 POSIX shell 示例。确保对应运行目录尚未存在。四个终端的相对路径分别基于各自仓库根目录。Paho Python 使用 `paho-mqtt==2.1.0`。

60 tick 快测，在模拟器工作区执行。

```bash
TZ=Asia/Shanghai python3 simulator/wuhan_yangtze_ais_simulator.py --offline --ticks 60 --interval 1 --sensors ais,radar,vision --epoch 2026-11-26T04:00:00Z --seed 42 --ais-off 900002222 --radar-noise-m 8 --radar-drop-rate 0.1 --vision-noise-m 15 --vision-drop-rate 0.2 --output-dir runtime/s05-smoke
python3 simulator/verify_sensor_observations.py --truth runtime/s05-smoke/truth.jsonl --messages runtime/s05-smoke/messages.jsonl --max-distance-m 100 --report runtime/s05-smoke/report.json
```

终端一在后端工作区启动服务，日志输出目录提前创建。

```bash
docker compose up -d mqtt postgis
mkdir -p runtime/s05-fusion
cd backend/map-service
mvn -B spring-boot:run -Dspring-boot.run.arguments='--spring.profiles.active=local --mqtt.broker=tcp://127.0.0.1:1883 --ais.timezone=Asia/Shanghai --fusion.enabled=true --fusion.own-ship-suppression.enabled=false --fusion.audit.enabled=true --fusion.audit.path=../../runtime/s05-fusion/fusion.jsonl --llm.advisory.enabled=false' > ../../runtime/s05-fusion/backend.log 2>&1
```

终端二在后端工作区采集 SSE，保持到发布结束并观察状态清理。

```bash
curl --noproxy 127.0.0.1 -fNsS http://127.0.0.1:8080/api/v2/risk > runtime/s05-fusion/risk.sse
```

终端三在模拟器工作区先订阅，等 `READY subscribed`。1200 s 为首轮采集预算，若运行未被完整覆盖，增大采集时长并重跑。

```bash
mkdir -p runtime/s05-capture
python3 simulator/capture_sensor_messages.py --host 127.0.0.1 --port 1883 --seconds 1200 --output runtime/s05-capture/received.jsonl --audit-output runtime/s05-capture/received-audit.jsonl
```

终端四在模拟器工作区发布。从当前 UTC 起步，每个 tick 按固定间隔推进。保存 epoch 于 manifest，以免旧绝对时刻干扰实时链路的时间判断。输入默认武汉路线从 0 s 开始，`--ticks 0` 使用模拟器的自然停止条件。

```bash
TZ=Asia/Shanghai python3 simulator/wuhan_yangtze_ais_simulator.py --host 127.0.0.1 --port 1883 --ticks 0 --interval 1 --start-at 0 --epoch "$(date -u +%Y-%m-%dT%H:%M:%SZ)" --sensors ais,radar,vision --seed 42 --ais-off 900002222 --radar-noise-m 8 --radar-drop-rate 0.1 --vision-noise-m 15 --vision-drop-rate 0.2 --output-dir runtime/s05-mqtt
```

等终端三退出并写完接收记录后进行核对。

```bash
python3 simulator/verify_sensor_observations.py --truth runtime/s05-mqtt/truth.jsonl --messages runtime/s05-capture/received.jsonl --max-distance-m 100 --report runtime/s05-mqtt/received-report.json
```

AIS 对照使用相同的路线与时间线，将发送参数改为 `--sensors ais`，移除 `--ais-off` 及噪声、丢帧选项。三个后端组合各用独立目录。比较按相对 tick 对齐，固定回归样例以原始事件顺序比较。快测或对照的发布流可重放，线上绝对时钟相关字段在结论中说明。用于时长分母的对照取本分支 `--fusion.enabled=false` 的运行，保留 `--fusion.audit.enabled=true`，将 `truth.jsonl`、`fusion.jsonl` 和 `risk.sse` 归集到 `runtime/s05-ais-baseline/`。

“两目标接近”使用交付件的确切启动命令，沿用独立订阅、审计和 SSE 采集流程，并归集证据到 `runtime/close-targets/`。记录运行命令、两目标身份和接近时段。数据尚未到位时，记录该行待联调，步骤 2 的交叉样本仍须通过。

## 3. 真值归属与报告

1. 第三方 MQTT 接收记录与发布清单对照，保存原始消息。扩展现有订阅器的可选 `--audit-output`，侧文件按原始消息所在接收记录行号保存 topic 和 payload SHA-256。原有 `received.jsonl` 与核对器接口继续可用。评测将实际接收、后端和真值按 UTC、来源和原始摘要关联，重复报文各自计数并在精度统计去重。
2. 复用模拟器核对器的逐 tick 同源匹配构造参考标签，使用真值位置和 100 m 门限。其报告里的 `observationIndex` 是同来源同一 tick 的索引。若观测/真值存在同基数且差 ≤20 m 的替代解或超出门限，列为真值归属不确定，单列数量与占比。该参考标签是几何归属估计，交叉用例另有预置精确身份。
3. AIS ID 直接对真值 ID。匿名轨按最早三个可判定、互相一致的不同观测 tick 锁定真值身份，然后回看整条轨迹。若无法锁定，单列并计入未覆盖。每条已分配且可判定观测核对它的参考身份与轨迹锁定身份，无法锁定的已分配观测计入准确率分母。统计正确率（正确分配数 ÷ 全部已分配可判定观测），覆盖率（正确分配数 ÷ 全部实际收到且可判定的非本船观测）。另报上游丢帧、未分配、歧义、迟到、自船抑制、重复轨和每个真值目标的 ID 切换。评测中保留因自船抑制而丢弃的可判定非本船观测作为漏配。
4. 以锁定身份关联 `900002222` 的轨迹记录与 SSE。检查 `targets[].id` 对应匿名 ID，取 `risk_assessment.risk_level` 和 `cpa_metrics`。连续三个 tick 使用该目标实际代表位置的 UTC 逐秒去重，SSE 重播、其他船触发的同一轨状态和只到达一次的高风险帧不能增加 tick 计数。输出首次确认、首次出现、首次 WARNING、各风险级持续时间、最大风险、最长缺帧间隔及初次确认后的 ID 序列。
5. 完整场景 05 的时长比例以从开场至最后一个真值 tick 的 1 s 时间轴统计。两次运行分别以首个真值时刻为零点，核对时间线完整且一致。每个 tick 取本船状态 UTC 对应该 tick 的最后一帧已收到的 SSE，按帧序号去重并排序。融合运行用已锁定的匿名 ID，对照运行用 MMSI `900002222`。目标等级为 WARNING 或 ALARM 时计 1 s。目标缺席或缺帧时单列秒数，不沿用前帧等级。报告融合运行高风险秒数、AIS 对照高风险秒数及两者之比。对照分母为 0 或时间线无法对齐时，比例记为不可计算并说明原因。该比例无验收门槛。
6. 近距场景逐一核对竞争分量与隔离后的首次可辨识续接。隔离次数按批次 UTC、来源、匹配阶段和竞争分量去重。串号次数按已接纳观测摘要去重，统计被分给另一身份轨迹的观测数。ID 切换按每个真值目标在可判定时间点的有效轨迹 ID 变化计数，隔离和缺测本身不计换号。优先使用交付件提供的观测级离线身份。只有位置真值时按本节第 2 项归属，另报不可判定样本和可判定范围。若未发生任何符合规则的歧义隔离，记录本次未覆盖该路径。

## 4. 审计字段与归档

| 阶段 | 最低字段 |
| --- | --- |
| 运行元数据 | run ID、后端/模拟器 SHA、路线哈希、时区、epoch、broker/topic、Fusion 总开关、本船半径抑制开关、门限、等待窗、样本跨度、租期、seed 与噪声/丢帧参数 |
| 接收与决策 | topic、sourceType、UTC、接收时刻、payload SHA-256、经纬度、sourceConfidence、qualityFlags、batch UTC、匹配阶段、竞争分量及其观测摘要、候选 ID/时间差/距离、选中边、最优与替代总代价、接纳或拒绝原因 |
| 轨迹与投影 | track ID、MMSI（若有）、暂定/确认/过期、轨迹上一观测时间、参与的观测摘要、位置/运动来源与各自 UTC、样本数和跨度、位置/SOG/COG、状态库是否接纳及拒绝原因 |
| 风险与 Agent | snapshotVersion、risk_object_id、SSE event_id 或 SSE 帧序号、发布时间、本船状态 UTC、target ID/状态 UTC、风险等级、DCPA/TCPA，快照候选 ID、affected_targets、触发/解析/发布状态 |

后端审计以可独立开关的 JSONL 输出，覆盖 Fusion 启用与 AIS 旁路。`RiskStreamPublisher` 在生成真实 SSE 帧序号后记录帧关联，使用 `snapshotVersion` 关联 Agent 快照，`risk_object_id` 用于交叉检查。保留订阅端 SSE 作为送达证据。证据附上码道开发会话、实际改动与测试报告，并记录评测是否包含真实模型。运行日志和报告按竞赛交付约定保存在交付证据目录。

## 5. 码道智能体提示词

```text
在 CodeArts 码道实施 docs/v1.4-sensor-fusion/step-4.md。在 simulator/capture_sensor_messages.py 新增可选 --audit-output，记录接收行号、topic、原始 payload SHA-256，保留已有格式。新增 simulator/evaluate_sensor_fusion.py 及 simulator/test_evaluate_sensor_fusion.py。评测 CLI 接受 --scenario s05 或 --scenario close-targets，以及 --truth --received --received-audit --fusion-audit --sse --report。s05 使用 --baseline-truth --baseline-fusion-audit --baseline-sse 计算时长比例，按 §3 第 5 项报告分子、分母、比例与缺帧秒数，比例仅作汇报。close-targets 按 §3 第 6 项报告隔离、串号和 ID 切换次数，支持 --observation-truth 读取交付件的可选观测级离线身份。按各场景要求检查输入，验收数据缺失或违反既有硬门槛时返回非零。覆盖正确归属、断链、串号、ID 切换、歧义分量计数、遮蔽导致低覆盖、重复风险帧、未满足连续 3 tick、时长对齐、缺帧与零分母。需要补后端审计时仅修改 tracking/fusion/FusionIngress.java、FusionProperties.java、risk/pipeline/ShipDispatcher.java、risk/transport/RiskStreamPublisher.java 及 backend/map-service/src/main/resources/application.properties 中相应记录点，按 §4 输出，不修改风险门槛、匹配算法或 MQTT 契约。
在模拟器工具工作区运行 python3 -B -m unittest discover -s simulator -p 'test_*.py' -v。在后端工作区运行 cd backend/map-service && mvn -B '-Dtest=*,!MapServiceApplicationTests' test，随后在 MQTT/PostGIS 可用时运行 mvn -B -Dtest=MapServiceApplicationTests test。先跑步骤 §2 中的 60 tick 命令，再跑 §1 的运行矩阵。正式融合与近距用例关闭 fusion.own-ship-suppression.enabled。将独立工作区证据按 §2 归集后，运行以下两条评测命令。近距场景有观测级真值时追加 --observation-truth 及文件路径。
python3 simulator/evaluate_sensor_fusion.py --scenario s05 --truth runtime/s05-mqtt/truth.jsonl --received runtime/s05-capture/received.jsonl --received-audit runtime/s05-capture/received-audit.jsonl --fusion-audit runtime/s05-fusion/fusion.jsonl --sse runtime/s05-fusion/risk.sse --baseline-truth runtime/s05-ais-baseline/truth.jsonl --baseline-fusion-audit runtime/s05-ais-baseline/fusion.jsonl --baseline-sse runtime/s05-ais-baseline/risk.sse --report runtime/s05-fusion/assessment.json
python3 simulator/evaluate_sensor_fusion.py --scenario close-targets --truth runtime/close-targets/truth.jsonl --received runtime/close-targets/received.jsonl --received-audit runtime/close-targets/received-audit.jsonl --fusion-audit runtime/close-targets/fusion.jsonl --sse runtime/close-targets/risk.sse --report runtime/close-targets/assessment.json
保留确切输入 SHA、参数、用例、命令、日志与退出码。黄思敏修正版尚未到位时，可先用 c8241ae 显式开启本船半径抑制生成后端诊断证据，正式场景 05 标明待复跑。近距数据未到位时单列待联调。完成本步后停下交审。
```

## Active Deviations

待实现时记录。
