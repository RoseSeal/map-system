package com.whut.map.map_service.risk.engine.collision;

/**
 * 为什么 CPA/TCPA 不可用（cpaValid=false）。两种情况对风险判定的含义不同。
 */
public enum CpaUnavailableReason {
    /** 本船或目标船缺少可用的速度矢量（航速无效，或在航时航向无效）：无法判断风险。 */
    MOTION_DATA_UNAVAILABLE,
    /** 两船相对速度接近零（平行同速或均静止）：不存在会聚趋势，按 SAFE 处理。 */
    NO_RELATIVE_MOTION
}
