package com.whut.map.map_service.llm.agent.graph;

public enum ManeuverActionType {
    ALTER_COURSE_STARBOARD,
    ALTER_COURSE_PORT,
    REDUCE_SPEED,
    REDUCE_TO_MINIMUM_SPEED,
    MAINTAIN_COURSE_AND_SPEED,
    INCREASE_LOOKOUT,
    NO_RECOMMENDATION,
    // 内河规则使用：鸣放声号、宽裕让清他船（不限定转向侧）、被让路船协助避让
    SOUND_SIGNAL,
    KEEP_CLEAR,
    ASSIST_GIVE_WAY
}
