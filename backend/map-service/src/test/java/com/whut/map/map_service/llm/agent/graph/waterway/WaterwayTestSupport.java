package com.whut.map.map_service.llm.agent.graph.waterway;

import java.io.InputStream;

/** 测试用：加载主代码资源中的武汉段河段表。 */
public final class WaterwayTestSupport {

    /** 场景 05 起点（W26–W28 一带，下行方位约 31°–35°）。 */
    public static final double SCENARIO05_LAT = 30.575418;
    public static final double SCENARIO05_LON = 114.293625;

    private WaterwayTestSupport() {
    }

    public static WaterwayReachTable wuhanTable() {
        try (InputStream in = WaterwayTestSupport.class.getResourceAsStream("/waterway/wuhan-reaches.csv")) {
            return WaterwayReachTable.fromCsv(in, 1500.0);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 从 (lat, lon) 沿真方位 bearingDeg 移动 meters 米。 */
    public static double[] offset(double lat, double lon, double bearingDeg, double meters) {
        double b = Math.toRadians(bearingDeg);
        double dLat = meters * Math.cos(b) / 111320.0;
        double dLon = meters * Math.sin(b) / (111320.0 * Math.cos(Math.toRadians(lat)));
        return new double[]{lat + dLat, lon + dLon};
    }
}
