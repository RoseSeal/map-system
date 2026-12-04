# 武汉模拟器雷达、视觉数据源

依据 `SIMULATOR_MESSAGE_FORMAT.md` 第 8 节。两路每条消息严格六字段，不含 MMSI 或跨源身份。真值仅写离线文件。

## 环境

Python 3.11 或更高，已有依赖 `paho-mqtt==2.1.0`，本机 MQTT broker。以下命令均从仓库根目录运行；Windows PowerShell 可以整行复制。输出目录必须不存在，订阅输出文件也拒绝覆盖。

## 离线复现

默认 60 tick、3 目标，本船 123456789 的 AIS 与真值保留，但雷达/视觉在生成前按 ID 排除本船，因此两路各 120 条期望（2 目标船 × 60 tick，实际条数受丢帧影响）。模拟器与核对器的本船 MMSI 默认都读 `backend/map-service/src/main/resources/application.properties` 的 `ais.own-ship-mmsi=123456789`，可用 `--own-ship-mmsi` 覆盖；核对器传 `none` 表示不排除任何目标。

```powershell
python simulator/wuhan_yangtze_ais_simulator.py --offline --ticks 60 --interval 1 --sensors ais,radar,vision --epoch 2026-11-26T04:00:00Z --seed 42 --ais-off 900002222 --radar-noise-m 8 --radar-drop-rate 0.1 --vision-noise-m 15 --vision-drop-rate 0.2 --output-dir runtime/demo-offline
python simulator/verify_sensor_observations.py --truth runtime/demo-offline/truth.jsonl --messages runtime/demo-offline/messages.jsonl --max-distance-m 100 --report runtime/demo-offline/report.json
```

核对器默认排除本船，`expected` 与匹配只统计非本船真值（默认 60 tick 为 120），本船真值仍参与 schema 校验但不计入缺失；`aisOffTargetIds` 也只取非本船目标，避免把 AIS 关闭的本船当作验收目标。显式 `--own-ship-mmsi none` 则保留全部目标，`expected` 为全部真值数。

## 目标接近场景

`--scenario close-approach` 在默认路线基础上构造两目标船相向运动，本船仍沿用默认路线。`--target-separation-m` 控制两目标全程最小间距（默认 50 m，必须为有限正数），最小间距等于该设置值（在轴线中点交汇时刻取得），不声称严格小于设置值。半长 500 m、速度 10 m/s，50 s 到达交汇点，固定 epoch 下逐 tick 可复现，保持六字段协议。

101 tick (1 s) 完整覆盖接近与远离，以下两套命令分别用 25 m/50 m 与 100 m/200 m：

```powershell
python simulator/wuhan_yangtze_ais_simulator.py --offline --ticks 101 --interval 1 --sensors ais,radar,vision --epoch 2026-11-26T04:00:00Z --seed 42 --ais-off 900002222 --scenario close-approach --target-separation-m 25 --output-dir runtime/demo-ca25
python simulator/verify_sensor_observations.py --truth runtime/demo-ca25/truth.jsonl --messages runtime/demo-ca25/messages.jsonl --max-distance-m 100 --proximity-threshold-m 50 --proximity-sample-interval-s 1 --report runtime/demo-ca25/report.json
```

```powershell
python simulator/wuhan_yangtze_ais_simulator.py --offline --ticks 101 --interval 1 --sensors ais,radar,vision --epoch 2026-11-26T04:00:00Z --seed 42 --ais-off 900002222 --scenario close-approach --target-separation-m 100 --output-dir runtime/demo-ca100
python simulator/verify_sensor_observations.py --truth runtime/demo-ca100/truth.jsonl --messages runtime/demo-ca100/messages.jsonl --max-distance-m 100 --proximity-threshold-m 200 --proximity-sample-interval-s 1 --report runtime/demo-ca100/report.json
```

核对器 `--proximity-threshold-m` 报告 `proximity` 字段：两目标最小间距 `minSeparationM`、目标对 `targetPair`（不含本船）、达成最小的最早 UTC 时刻 `minSeparationUtc`、间距严格小于门限的连续时段 `intervals`（每段含 `sampleCount`）。`--proximity-sample-interval-s` 提供时，相邻样本 UTC 间隔超过其 1.5 倍视为缺口，断开当前区间；不提供时按相邻样本连续合并，调用方可据 `sampleCount` 判断区间内是否含缺口。`--target-separation-m`、`--proximity-threshold-m` 与 `--proximity-sample-interval-s` 均拒绝 NaN/Inf/非正数。

## 真实 MQTT 发布订阅

终端一先启动订阅，看到 `READY subscribed` 后再执行终端二。订阅时长应覆盖整段发布，期间避免其他程序向相同 topic 发布。

```powershell
python simulator/capture_sensor_messages.py --host 127.0.0.1 --port 1883 --seconds 75 --output runtime/demo-received.jsonl
```

终端二：

```powershell
python simulator/wuhan_yangtze_ais_simulator.py --host 127.0.0.1 --port 1883 --ticks 60 --interval 1 --sensors ais,radar,vision --epoch 2026-11-26T04:00:00Z --seed 42 --ais-off 900002222 --radar-noise-m 8 --radar-drop-rate 0.1 --vision-noise-m 15 --vision-drop-rate 0.2 --output-dir runtime/demo-mqtt
```

订阅完成后核对实际接收到的消息（核对器默认读 `application.properties` 排除本船，与发布端一致）：

```powershell
python simulator/verify_sensor_observations.py --truth runtime/demo-mqtt/truth.jsonl --messages runtime/demo-received.jsonl --max-distance-m 100 --report runtime/demo-mqtt/received-report.json
```

## 参数与产物

- `--sensors` 为逗号分隔的 ais/radar/vision，默认 ais，不能重复或为空。传感器 topic 固定；`--topic` 仅自定义 AIS topic，核对器和订阅器对应使用 `--ais-topic`。
- 两路噪声标准差以米计，每轴独立高斯；丢帧为每目标每 tick 的伯努利试验，概率在 0..1。丢帧与噪声各用独立随机序列；改变另一路参数不影响本路。
- `--seed`、`--epoch`、`--interval`、`--start-at` 和路线共同确定结果。epoch 需要明确时区；固定 epoch 时用 tick 序号推进，不依赖实际运行耗时。AIS 的旧 MSGTIME 字段保持本地无时区格式，UTC 时间同时用于真值与传感器。跨时区比较 AIS 字节时需要相同主机时区。
- `--ais-off` 可重复指定已存在船舶。`--dropout MMSI:START:END` 和 `--jump MMSI:TIME:LAT` 仅影响 AIS，jump 只影响首次达到时间的一条报文。
- `--own-ship-mmsi` 指定雷达/视觉排除的本船 MMSI，默认读 `application.properties` 的 `ais.own-ship-mmsi`。本船 AIS 报文与真值保留，仅两路观测排除；关闭 AIS 的目标（如 900002222）仍被两路观测。
- `--scenario default|close-approach` 选择场景。`close-approach` 下 `--target-separation-m`（默认 50 m，有限正数）控制两目标船最小间距，本船仍用默认路线，保持六字段协议与固定 epoch 复现。
- `truth.jsonl` 保存原始采样精度位置、timestampUtc、targetId、aisEnabled。`messages.jsonl` 保存 `{topic,payload}`。`manifest.json` 保存 mode、场景参数（含 own_ship_mmsi/scenario/target_separation_m）、路线哈希与数据文件 SHA256。mode=mqtt 是发布端成功发送记录，独立订阅证据在订阅输出及 `.meta.json`。
- `sourceConfidence` 是演示假设常量，RADAR=0.85、VISION=0.70；不从真实误差反推。噪声非零填 `POSITION_NOISE`，零噪声填空数组。
- 核对器按规范化 UTC 时间和位置做最大匹配数优先、最小总距离的最优一对一匹配，报告中保存每条离线匹配，可追溯到关闭 AIS 目标。`--own-ship-mmsi` 使 `expected` 与匹配排除本船；`--proximity-threshold-m` 报告非本船目标最小间距、目标对、UTC 最小时刻和门限内连续时段。missing 是真值缺少门限内匹配的数量；unmatched 是多余或超门限观测数量，并非直接等同配置丢帧概率。
- 验收要求非空非本船真值、至少一个全程关闭 AIS 的目标、其他开机目标确实有 AIS 报文、每艘关闭目标两路均有观测且 AIS=0、无未匹配观测。失败返回非零退出码，无匹配时误差为 null。

## 12月7日轮交付的实测结果（运行日期：2026-12-04）

默认场景 60 tick、3 目标，真值 180 条（本船 123456789 保留）。本船排除雷达/视觉后，两路各 120 期望；离线 60 tick 雷达 105、视觉 103 条（丢帧后），核对 `expected=120`、`pass=true`。

| 来源 | 期望 | 观测/匹配 | 缺失 | 未匹配 | 平均误差 m | RMSE m | 最大误差 m |
|---|---:|---:|---:|---:|---:|---:|---:|
| RADAR | 120 | 105 | 15 | 0 | 9.763 | 11.346 | 33.251 |
| VISION | 120 | 103 | 17 | 0 | 19.287 | 21.134 | 44.598 |

close-approach 101 tick 两套命令（`--proximity-sample-interval-s 1`）：

| 设置 | 最小间距 m | 目标对 | 最小时刻 | 门限内时段 | 样本数 |
|---|---:|---|---|---|---:|
| `--target-separation-m 25 --proximity-threshold-m 50` | 25.0 | [900001222, 900002222] | 04:00:50Z | 04:00:48Z–04:00:52Z | 5 |
| `--target-separation-m 100 --proximity-threshold-m 200` | 100.0 | [900001222, 900002222] | 04:00:50Z | 04:00:42Z–04:00:58Z | 17 |

最小间距等于 `--target-separation-m` 设置值，门限内各 tick 间距严格小于 `--proximity-threshold-m`。此结果是本机测试，不代表人工验收。

## 限制与测试

这是三条合成航迹的传感器观测模拟，不模拟真实传感器视场、遮挡、检测模型或速度误差；不修改后端融合接口。位置接近、交叉或噪声过大时，仅凭位置的身份归属会有歧义。QoS 0 的发送日志不能替代订阅日志。本轮执行离线验证；上一轮MQTT发布与订阅证据属于旧实现，不代表本轮已重新进行MQTT实收验证。运行产物在内存中累计，适合本轮有限场景。

```powershell
python -B -m unittest discover -s simulator -p 'test_*.py' -v
```

本轮实现、回归修复和测试由码道GLM-5.2智能体实际生成保存；Codex负责审查、独立离线验收、源码哈希和交付证据整理，并核正本文运行日期、期望数与MQTT验证范围的表述。会话与截图随竞赛材料交付。

本船配置说明：CLI每次启动读取后端配置；直接构造 `SimulationConfig()` 时，库默认值为 `123456789`，如后端配置改变，调用方应传入 `own_ship_mmsi=load_own_ship_mmsi()` 或显式ID。核对器默认调用会重新读取配置。两端自定义ID必须保持一致；本船ID不得与两艘目标ID冲突。
