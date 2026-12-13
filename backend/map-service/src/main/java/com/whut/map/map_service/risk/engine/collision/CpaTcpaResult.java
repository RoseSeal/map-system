package com.whut.map.map_service.risk.engine.collision;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class CpaTcpaResult {

    private String targetMmsi; // 目标船舶的MMSI
    private double cpaDistance; // CPA距离
    private double tcpaTime;    // TCPA时间
    private boolean isApproaching; // TCPA > 0 表示正在接近
    /**
     * True when both ships have a usable velocity (valid SOG, and valid COG unless SOG is 0)
     * and relative motion supports a CPA/TCPA calculation.
     * Otherwise cpaDistance is the current separation and tcpaTime is a sentinel (0)
     * that must not be used for risk classification.
     */
    @Builder.Default
    private boolean cpaValid = true;
    /** Why cpaValid is false; null when cpaValid is true. */
    private CpaUnavailableReason unavailableReason;

}