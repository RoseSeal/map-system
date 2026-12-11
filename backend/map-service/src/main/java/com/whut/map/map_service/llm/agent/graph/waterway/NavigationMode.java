package com.whut.map.map_service.llm.agent.graph.waterway;

/**
 * 船舶相对航道的航行方式，由对地航向与所在河段下行方位的夹角判定。
 */
public enum NavigationMode {
    DOWNBOUND,
    UPBOUND,
    CROSSING_RIVER,
    UNDETERMINED
}
