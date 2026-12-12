package com.whut.map.map_service.risk.engine.encounter;

/**
 * Encounter situation types between two ships.
 */
public enum EncounterType {
    HEAD_ON,    // 对遇：两船相向，互视对方为船头
    OVERTAKING, // 追越：一船在另一船船尾弧内、航向近似同向且正在接近（谁追越谁见 EncounterClassificationResult.ownShipOvertaking）
    CROSSING,   // 交叉：其余有效的相遇几何态势
    UNDEFINED   // 无法判定：数据不足（COG 无效等），或同向前后船距离不在缩小（不构成追越，规则未规定让路关系）
}
