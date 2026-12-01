# Step 1 — 雷达、视觉契约适配与 MQTT 订阅

> upstream: [OVERVIEW.md](OVERVIEW.md)  
> target: 2026-12-01  
> status: draft

## 1. 目标与边界

在现有 MQTT 客户端接收雷达与视觉观测。交付可测试的输入对象、校验与来源路由。下一步在同一入口替换仅记录接收结果的传感器处理。AIS 继续由原 Mapper 和 Dispatcher 处理，本步没有传感器目标写入风险。

## 2. 文件与验收

Java 目录以前缀 `backend/map-service/src/{main,test}/java/com/whut/map/map_service/` 为准。

| 文件 | 改动 |
| --- | --- |
| `tracking/fusion/SensorObservation.java` | 不可变输入对象，保存来源、UTC `Instant`、经纬度、原始置信度和标签。入站信封另带接收时间和 payload 摘要。 |
| `source/sensor/mqtt/SensorObservationMapper.java` | 共用严格 JSON 校验及两个 topic 常量，解析失败给出原因。仅对传感器使用严格读取设置。 |
| `source/ais/mqtt/AisMessageListener.java`、`source/ais/config/MqttConfig.java` | 复用既有连接，先按 topic 路由。保留 AIS 订阅及处理，开关开启后加两路，重连后核对三路均恢复。 |
| `tracking/fusion/FusionProperties.java`、`backend/map-service/src/main/resources/application.properties` | 新增默认关闭的 `fusion.enabled` 和 `fusion.own-ship-suppression.enabled`。后者由步骤 2 在旧数据模式读取。 |
| `source/sensor/mqtt/SensorObservationMapperTest.java`、`source/ais/mqtt/AisMessageListenerTest.java` | 覆盖严格契约、订阅集合和 AIS 原路径。 |

测试包括两个合法来源、空标签、未知合法标签、边界值、非法 UTC、缺失或重复字段、额外 MMSI、topic 与来源不符、字符串或布尔伪装数值、非有限数、重复标签、未知 topic。传感器坏包不阻断下一条 AIS。检查两项开关默认关闭，MQTT 订阅只由 Fusion 总开关控制。

## 3. 码道智能体提示词

```text
在 CodeArts 码道实现 docs/v1.4-sensor-fusion/step-1.md，先确认当前分支承接 4a25ef0 及已审阅计划。Java 路径相对 backend/map-service/src/main/java/com/whut/map/map_service，测试在对应 src/test/java 目录。新增 tracking/fusion/SensorObservation.java、FusionProperties.java 和 source/sensor/mqtt/SensorObservationMapper.java。修改 source/ais/config/MqttConfig.java、source/ais/mqtt/AisMessageListener.java 和 backend/map-service/src/main/resources/application.properties。订阅与分流以现有配置的 AIS topic 和两条固定传感器 topic 为准，融合关闭时沿用原 AIS 回调与订阅。启用时检查订阅初始化及断线恢复。声明 fusion.enabled=false 与 fusion.own-ship-suppression.enabled=false，并验证后者独立于订阅开关。实现严格六字段校验并记录 topic、拒收原因、UTC、原始负载 SHA-256 与接收时间，合法输入保留质量字段。新增 SensorObservationMapperTest 和 AisMessageListenerTest，覆盖本步 §2，启用开关也只记录传感器接收。
运行 cd backend/map-service && mvn -B -Dtest=SensorObservationMapperTest,AisMessageListenerTest,AisMessageMapperTest test，要求全部通过。回报文件、测试计数与码道会话记录，完成本步后停下。
```

## Active Deviations

待实现时记录。
