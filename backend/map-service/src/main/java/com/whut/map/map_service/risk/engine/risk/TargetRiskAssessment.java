package com.whut.map.map_service.risk.engine.risk;

import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class TargetRiskAssessment {
    private String targetId;
    private String riskLevel;
    private double cpaDistanceMeters;
    private double tcpaSeconds;
    private boolean approaching;
    private String explanationSource;
    private String explanationText;
    
    @Builder.Default
    private double riskScore = 0.0;
    
    @Builder.Default
    private double riskConfidence = 1.0;
    
    private EncounterType encounterType;
    private Double domainPenetration;

    /**
     * False when the ship motion data needed for CPA/TCPA is unavailable, so the risk cannot be judged.
     * riskLevel then stays SAFE for compatibility, but consumers must not read it as "danger cleared".
     * If domain penetration alone raises the level above SAFE, the level is trusted and this stays true.
     */
    @Builder.Default
    private boolean riskDeterminable = true;
}
