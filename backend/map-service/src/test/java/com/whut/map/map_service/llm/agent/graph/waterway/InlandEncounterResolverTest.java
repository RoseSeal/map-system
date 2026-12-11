package com.whut.map.map_service.llm.agent.graph.waterway;

import com.whut.map.map_service.llm.agent.graph.InlandSituation;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport.SCENARIO05_LAT;
import static com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport.SCENARIO05_LON;
import static org.assertj.core.api.Assertions.assertThat;

class InlandEncounterResolverTest {

    private static final double DOWN = 31.0;   // 场景 05 一带下行方位附近
    private static final double UP = 211.0;

    private final WaterwayReachTable table = WaterwayTestSupport.wuhanTable();

    private InlandAssessment assess(double ownCog, double tgtBearing, double tgtCog,
                                    EncounterType type, boolean ownOvertaking) {
        double[] tgt = WaterwayTestSupport.offset(SCENARIO05_LAT, SCENARIO05_LON, tgtBearing, 800.0);
        return InlandEncounterResolver.assess(table, NavigationModeThresholds.DEFAULT,
                SCENARIO05_LAT, SCENARIO05_LON, ownCog, tgt[0], tgt[1], tgtCog, type, ownOvertaking).orElseThrow();
    }

    @Test
    void downboundOwnShipIsStandOnWhenMeetingUpboundTarget() {
        // 场景 05 目标 1：本船下行，目标上行对驶。COLREGS 判为双方右转，内河规则下本船为被让路船
        InlandAssessment a = assess(29.6, 30.0, 209.6, EncounterType.HEAD_ON, false);
        assertThat(a.ownMode()).isEqualTo(NavigationMode.DOWNBOUND);
        assertThat(a.targetMode()).isEqualTo(NavigationMode.UPBOUND);
        assertThat(a.situation()).isEqualTo(InlandSituation.HEAD_ON_ALONG_FAIRWAY);
        assertThat(a.ownShipRole()).isEqualTo(OwnShipRole.STAND_ON);
        assertThat(a.limitations()).contains(InlandEncounterResolver.MEETING_SIDE_NOT_OBSERVABLE,
                InlandEncounterResolver.THRESHOLDS_PROVISIONAL);
    }

    @Test
    void upboundOwnShipGivesWayToDownboundTarget() {
        InlandAssessment a = assess(UP, 210.0, DOWN, EncounterType.HEAD_ON, false);
        assertThat(a.situation()).isEqualTo(InlandSituation.HEAD_ON_ALONG_FAIRWAY);
        assertThat(a.ownShipRole()).isEqualTo(OwnShipRole.GIVE_WAY);
    }

    @Test
    void overtakingFollowsRiskEngineGeometry() {
        // 场景 05 目标 2：本船从后方追越同向目标
        InlandAssessment own = assess(29.6, 60.0, 29.6, EncounterType.OVERTAKING, true);
        assertThat(own.situation()).isEqualTo(InlandSituation.OVERTAKING);
        assertThat(own.ownShipRole()).isEqualTo(OwnShipRole.GIVE_WAY);
        assertThat(own.limitations()).contains(InlandEncounterResolver.OVERTAKING_CONSENT_NOT_OBSERVABLE);

        InlandAssessment overtaken = assess(29.6, 210.0, 29.6, EncounterType.OVERTAKING, false);
        assertThat(overtaken.ownShipRole()).isEqualTo(OwnShipRole.STAND_ON);
    }

    @Test
    void crossingShipGivesWayToShipAlongFairwayRegardlessOfSide() {
        // 本船横越，目标在本船左舷顺航道下行：COLREGS 会判本船为直航船，内河规则下横越船让路
        InlandAssessment own = assess(121.0, 0.0, DOWN, EncounterType.CROSSING, false);
        assertThat(own.ownMode()).isEqualTo(NavigationMode.CROSSING_RIVER);
        assertThat(own.situation()).isEqualTo(InlandSituation.CROSSING_RIVER_VS_ALONG_FAIRWAY);
        assertThat(own.ownShipRole()).isEqualTo(OwnShipRole.GIVE_WAY);

        InlandAssessment target = assess(DOWN, 120.0, 301.0, EncounterType.CROSSING, false);
        assertThat(target.ownShipRole()).isEqualTo(OwnShipRole.STAND_ON);
    }

    @Test
    void twoCrossingShipsOnSameFlowUseStarboardRule() {
        // 两船都向东南横越且略偏下行；目标在本船右舷（相对方位约 90°）
        InlandAssessment a = assess(111.0, 201.0, 111.0, EncounterType.CROSSING, false);
        assertThat(a.situation()).isEqualTo(InlandSituation.CROSSING_RIVER_SAME_FLOW);
        assertThat(a.ownShipRole()).isEqualTo(OwnShipRole.GIVE_WAY);

        InlandAssessment b = assess(111.0, 21.0, 111.0, EncounterType.CROSSING, false);
        assertThat(b.ownShipRole()).isEqualTo(OwnShipRole.STAND_ON);
    }

    @Test
    void twoCrossingShipsOnOppositeFlowUpboundGivesWay() {
        // 本船横越且略偏上行（与下行方位夹角 110°），目标横越且略偏下行（夹角 70°）
        InlandAssessment a = assess(141.0, 90.0, 321.0, EncounterType.CROSSING, false);
        assertThat(a.situation()).isEqualTo(InlandSituation.CROSSING_RIVER_OPPOSITE_FLOW);
        assertThat(a.ownShipRole()).isEqualTo(OwnShipRole.GIVE_WAY);
    }

    @Test
    void sameDirectionWithoutOvertakingHasNoGiveWayRule() {
        InlandAssessment a = assess(DOWN, 120.0, DOWN, EncounterType.CROSSING, false);
        assertThat(a.situation()).isEqualTo(InlandSituation.SAME_DIRECTION_ALONG_FAIRWAY);
        assertThat(a.ownShipRole()).isEqualTo(OwnShipRole.NOT_APPLICABLE);
    }

    @Test
    void ambiguousCourseIsUndetermined() {
        InlandAssessment a = assess(76.0, 30.0, 209.6, EncounterType.CROSSING, false);
        assertThat(a.ownMode()).isEqualTo(NavigationMode.UNDETERMINED);
        assertThat(a.situation()).isEqualTo(InlandSituation.UNDETERMINED);
        assertThat(a.ownShipRole()).isEqualTo(OwnShipRole.UNKNOWN);
    }

    @Test
    void ownShipOutsideTableFallsBackToColregs() {
        Optional<InlandAssessment> a = InlandEncounterResolver.assess(table, NavigationModeThresholds.DEFAULT,
                31.0, 122.5, 0.0, 31.01, 122.5, 180.0, EncounterType.HEAD_ON, false);
        assertThat(a).isEmpty();
        assertThat(InlandEncounterResolver.assess(WaterwayReachTable.empty(), NavigationModeThresholds.DEFAULT,
                SCENARIO05_LAT, SCENARIO05_LON, 29.6, SCENARIO05_LAT, SCENARIO05_LON, 209.6,
                EncounterType.HEAD_ON, false)).isEmpty();
    }
}
