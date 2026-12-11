package com.whut.map.map_service.llm.agent.graph.waterway;

/**
 * 河段表中的一段直河段：起止点沿下行方向排列，downstreamBearingDeg 为下行方位（真北起顺时针）。
 */
public record WaterwayReach(
        String reachId,
        double lonFrom,
        double latFrom,
        double lonTo,
        double latTo,
        double downstreamBearingDeg,
        boolean bend,
        boolean edge
) {}
