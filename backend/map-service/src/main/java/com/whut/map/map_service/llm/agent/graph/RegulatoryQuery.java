package com.whut.map.map_service.llm.agent.graph;

import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import com.whut.map.map_service.shared.domain.RiskLevel;

/**
 * @param regime          规则体系；null 按 COLREGS 处理
 * @param inlandSituation 内河会遇态势，仅 regime 为内河体系时使用
 */
public record RegulatoryQuery(
        EncounterType encounterType,
        OwnShipRole ownShipRole,
        RiskLevel riskLevel,
        VisibilityCondition visibilityCondition,
        RuleRegime regime,
        InlandSituation inlandSituation
) {
    public RegulatoryQuery(EncounterType encounterType, OwnShipRole ownShipRole,
                           RiskLevel riskLevel, VisibilityCondition visibilityCondition) {
        this(encounterType, ownShipRole, riskLevel, visibilityCondition, RuleRegime.COLREGS, null);
    }
}
