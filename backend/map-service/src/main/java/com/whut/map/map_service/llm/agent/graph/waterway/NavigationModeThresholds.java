package com.whut.map.map_service.llm.agent.graph.waterway;

/**
 * 航行方式判定阈值（度）。默认值 30/60/120/150 是论文条目表第 6.2 节的暂定值，需在真实 AIS 上标定。
 */
public record NavigationModeThresholds(
        double downboundMaxDeg,
        double crossingMinDeg,
        double crossingMaxDeg,
        double upboundMinDeg
) {
    public static final NavigationModeThresholds DEFAULT = new NavigationModeThresholds(30.0, 60.0, 120.0, 150.0);
}
