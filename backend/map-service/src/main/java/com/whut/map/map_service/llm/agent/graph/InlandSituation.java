package com.whut.map.map_service.llm.agent.graph;

/**
 * 内河会遇态势。与 COLREGS 的 EncounterType 不同，内河让路关系取决于两船是上行、下行还是横越，
 * 需要结合所在河段的下行方位判定。
 */
public enum InlandSituation {
    /** 两船顺航道行驶、方向相反（对驶相遇，第十条：上行船避让下行船）。 */
    HEAD_ON_ALONG_FAIRWAY,
    /** 一船从另一船正横后大于 22.5° 赶上（第十一条：追越船避让）。 */
    OVERTAKING,
    /** 一船横越、另一船顺航道行驶（第十二条（一）：横越船避让顺航道船）。 */
    CROSSING_RIVER_VS_ALONG_FAIRWAY,
    /** 两横越船同流向交叉相遇（第十二条（二）：右舷有他船者让路）。 */
    CROSSING_RIVER_SAME_FLOW,
    /** 两横越船不同流向相遇（第十二条（三）：上行船避让下行船）。 */
    CROSSING_RIVER_OPPOSITE_FLOW,
    /** 两船同向顺航道行驶且未构成追越（第十三条尾随等，规则未规定让路关系）。 */
    SAME_DIRECTION_ALONG_FAIRWAY,
    /** 有船的航行方式无法判定，让路关系不能确定。 */
    UNDETERMINED
}
