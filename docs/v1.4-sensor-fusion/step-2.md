# Step 2 — 时间分桶、目标关联与轨迹状态

> upstream: [OVERVIEW.md](OVERVIEW.md) §Design  
> prerequisite: [step-1](step-1.md)  
> target: 2026-12-03  
> status: draft

## 1. 目标与边界

以纯 Java 逻辑实现批次和轨迹决策，用可控时钟及带已知身份的样本验收。Fusion 接受已有 AIS `ShipStatus` 或 `SensorObservation`，每个封桶产生有序的决策和可选目标状态，步骤 3 才接入运行时。使用注入的接收时钟与确定的 run ID 测试，不睡眠等待。

## 2. 文件与实现顺序

| 文件（Java 包 `tracking/fusion`） | 责任 |
| --- | --- |
| `ObservationBatcher.java`、`FusionProperties.java` | UTC 分桶、关闭期限、顺序、最后一桶定时可清空、批内去重和迟到拒绝。暴露当前可关闭批次供调用方驱动，限制待处理容量并记录溢出。 |
| `TargetAssociation.java` | 使用现有米制地理工具，做候选门控及最大匹配数、最小总距离和同等基数的替代解检查。有竞争的分量与无竞争分量独立求解。关联结果区分无门内候选、竞争失败、歧义与自船抑制，只有第一种允许参与新生。 |
| `FusionEngine.java`、`TrackedTarget.java` | 仅在旧数据开关开启时执行本船半径抑制及缺锚点隔离。管理 AIS 锚点、暂定/确认轨、各源观测、ID 与租期，生成可发布状态和逐条审计决定。决策至少含轨迹 ID、原始观测摘要、位置来源、运动来源和观测时间。 |
| `SensorMotionEstimator.java` | 从单一来源的短历史拟合速度向量，按概览的窗口、样本数、跨度、速度边界输出 SOG/COG 或缺失。 |

时间桶以已经接收到的最早事件时刻优先，且到首包等待期限才封桶。启用模式由步骤 3 串行驱动。在纯 AIS 桶保持 AIS 接收次序。同 ID 同时刻的重复 AIS 锚点取第一条可用状态，与原存储接受顺序一致。先用本 tick 的有效 AIS 锚点作为匹配输入，再按接收顺序提交 AIS 状态。没有有效速度的历史 AIS 样本不外推。测试需要覆盖单路观测、同 tick 两路重复观测与短时全丢后的续接。

## 3. 验收

- `ObservationBatcherTest` 覆盖等价 UTC、乱序在等待窗内收齐、封桶后迟到、最后一桶、重复报文及待处理容量。
- `TargetAssociationTest` 覆盖局部贪心使全局匹配数下降的反例、同源一对一、跨源同时命中同一 AIS、边界距离、次优代价差触发拒配及观测排列不改变决策。
- `FusionEngineTest` 覆盖开关默认关闭时保留距本船 60 m 的真实视觉观测，以及无本船锚点也可处理传感器输入。开启旧数据模式时覆盖雷达 45 m、视觉 60 m 的内外边界、缺本船锚点隔离和本船不成轨。其余覆盖两源建一条轨、已知交叉中无串号且不生新轨、暂定过期、匿名确认与短丢帧续接、过期后新 ID、MMSI 保留与动态身份冲突。
- `SensorMotionEstimatorTest` 覆盖已知东/北航迹的单位与角度、12 s 最小跨度、缺帧、重复时间、静止和单点跳变/不合格估计，以及由雷达切到视觉时不拼接两个来源的历史。

## 4. 码道智能体提示词

```text
在 CodeArts 码道实施 docs/v1.4-sensor-fusion/step-2.md。使用 step-1 的 SensorObservation，修改 backend/map-service/src/main/java/com/whut/map/map_service/tracking/fusion/FusionProperties.java，同目录新增 ObservationBatcher.java、TargetAssociation.java、FusionEngine.java、TrackedTarget.java、SensorMotionEstimator.java。按 OVERVIEW.md §Design 的数值参数实现，求解顺序与审计决定按 step-2 §2。只有 fusion.own-ship-suppression.enabled=true 才做雷达 45 m、视觉 60 m 的本船半径抑制及缺锚点隔离。匹配比较基数优先、距离次之，保留 20 m 歧义门限。记录批次 UTC、来源、阶段、被隔离的连通分量与观测摘要。用可控接收时钟，输出决策供下一步桥接。观测原始质量字段随来源保留，每轨每批至多一个对外状态。全程无真值依赖。
在对应测试包新增 ObservationBatcherTest、TargetAssociationTest、FusionEngineTest、SensorMotionEstimatorTest，落实本步 §3 的可判定样例。运行 cd backend/map-service && mvn -B -Dtest=ObservationBatcherTest,TargetAssociationTest,FusionEngineTest,SensorMotionEstimatorTest,SensorObservationMapperTest,AisMessageMapperTest test，要求全部通过。回报新增接口、测试计数、算法上界与码道会话记录，完成本步后停下。
```

## Active Deviations

待实现时记录。
