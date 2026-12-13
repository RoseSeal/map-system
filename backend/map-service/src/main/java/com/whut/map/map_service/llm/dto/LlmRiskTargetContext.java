package com.whut.map.map_service.llm.dto;

import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class LlmRiskTargetContext {
    private String targetId;
    private RiskLevel riskLevel;
    private Double currentDistanceNm;
    private Double relativeBearingDeg;
    private double dcpaNm;
    private double tcpaSec;
    private boolean approaching;
    private double longitude;
    private double latitude;
    private double speedKn;
    private double courseDeg;
    private Double confidence;
    private Double riskScore;
    private Double domainPenetration;
    private String ruleExplanation;
    private EncounterType encounterType;
    /** 由 EncounterRoleResolver 判定的本船角色；旧快照可能为 null。 */
    private OwnShipRole ownShipRole;
    /** False when motion data is unavailable and riskLevel (SAFE) does not mean the danger has cleared. */
    @Builder.Default
    private boolean riskDeterminable = true;
}
