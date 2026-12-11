package com.whut.map.map_service.llm.agent.graph;

import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;

import java.util.List;
import java.util.Map;

/**
 * @param regime                     所属规则体系
 * @param applicableInlandSituations 内河规则适用的会遇态势（COLREGS 规则为空）
 * @param recommendedActionIdsByRole 按本船角色区分的推荐动作；某角色有条目时取代 recommendedActionIds
 */
public record Rule(
        String ruleId,
        String ruleNumber,
        String title,
        String part,
        String section,
        String summaryEn,
        String summaryZh,
        String principle,
        String sourceCitation,
        List<EncounterType> applicableSituations,
        List<OwnShipRole> applicableRoles,
        List<String> recommendedActionIds,
        List<String> limitations,
        String fullText,
        RuleRegime regime,
        List<InlandSituation> applicableInlandSituations,
        Map<OwnShipRole, List<String>> recommendedActionIdsByRole
) {
    public List<String> recommendedActionIdsFor(OwnShipRole role) {
        if (recommendedActionIdsByRole != null && role != null && recommendedActionIdsByRole.containsKey(role)) {
            return recommendedActionIdsByRole.get(role);
        }
        return recommendedActionIds;
    }
}
