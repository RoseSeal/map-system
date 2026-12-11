package com.whut.map.map_service.risk.engine.encounter;

import lombok.Builder;
import lombok.Data;

/**
 * Result of encounter classification for a target ship.
 */
@Data
@Builder
public class EncounterClassificationResult {
    private String targetId;
    private EncounterType encounterType;
    /** 目标相对本船船头的方位角，[0, 360)，顺时针，以本船 COG 为参考轴。 */
    private double relativeBearingDeg;
    /** 两船航向的最小角度差，[0, 180]。 */
    private double courseDifferenceDeg;
    /**
     * 仅对 OVERTAKING 有意义：true 表示本船从目标正横后大于 22.5° 赶上目标（本船为追越船），
     * false 表示目标从本船正横后赶上本船（目标为追越船）。
     */
    @Builder.Default
    private boolean ownShipOvertaking = false;
    @Builder.Default
    private OwnShipRole ownShipRole = OwnShipRole.UNKNOWN;
}
