package com.whut.map.map_service.risk.engine.encounter;

import com.whut.map.map_service.risk.config.EncounterProperties;
import com.whut.map.map_service.shared.domain.ShipStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EncounterClassifierTest {

    private EncounterClassifier classifier;
    private EncounterProperties props;

    @BeforeEach
    void setUp() {
        props = new EncounterProperties();
        classifier = new EncounterClassifier(props);
    }

    @Test
    void testHeadOn() {
        // 正对遇: ownCOG=0, target at 0 (bearingOwnToTarget=0), targetCOG=180
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(30.1).longitude(114.0).cog(180.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.HEAD_ON, result.getEncounterType());
    }

    @Test
    void testHeadOnBoundary() {
        // 准对遇（边界内）: ownCOG=0, target at 15 (bearingOwnToTarget=15), targetCOG=180
        // courseDiff = 180 >= 170
        // relBearing = 15 <= 15
        // target relBearing to own: trueBearing(tgt->own) = 195. relBearingFromTarget = (195-180) = 15 <= 15
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        // Calculate lat/lon for bearing 15
        double dist = 0.01;
        double lat2 = 30.0 + dist * Math.cos(Math.toRadians(15.0));
        double lon2 = 114.0 + dist * Math.sin(Math.toRadians(15.0));
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(lat2).longitude(lon2).cog(180.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.HEAD_ON, result.getEncounterType());
    }

    @Test
    void testCrossingInsteadOfHeadOnDueToBearing() {
        // 准对遇（边界外，方位超 15°）
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        double dist = 0.01;
        double lat2 = 30.0 + dist * Math.cos(Math.toRadians(20.0));
        double lon2 = 114.0 + dist * Math.sin(Math.toRadians(20.0));
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(lat2).longitude(lon2).cog(180.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.CROSSING, result.getEncounterType());
    }

    @Test
    void testOvertaking() {
        // 正追越: ownCOG=0, target at 180 (bearingOwnToTarget=180), targetCOG=0
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(29.9).longitude(114.0).cog(0.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.OVERTAKING, result.getEncounterType());
    }

    @Test
    void testCrossingInsteadOfOvertakingDueToCourseDiff() {
        // 追越误判修正：在船尾弧但反向
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(29.9).longitude(114.0).cog(180.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.CROSSING, result.getEncounterType());
    }

    @Test
    void testUndefinedDueToInvalidCog() {
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(360.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(30.1).longitude(114.0).cog(180.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.UNDEFINED, result.getEncounterType());
    }

    @Test
    void testOvertakingTargetIsNotOwnShipOvertaking() {
        // 目标从本船船尾赶上：本船是被追越船
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(29.9).longitude(114.0).cog(0.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertFalse(result.isOwnShipOvertaking());
        assertEquals(OwnShipRole.STAND_ON, new EncounterRoleResolver().resolve(result));
    }

    @Test
    void testOwnShipOvertakingTargetAhead() {
        // 本船从目标正后方赶上（目标在本船正前方、同向）：原先落入 CROSSING 并判为让路，
        // 现在应判为追越，本船为追越船（让路）
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(30.01).longitude(114.0).cog(0.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.OVERTAKING, result.getEncounterType());
        assertTrue(result.isOwnShipOvertaking());
        assertEquals(OwnShipRole.GIVE_WAY, new EncounterRoleResolver().resolve(result));
    }

    @Test
    void testOwnShipOvertakingFromTargetPortQuarter() {
        // 场景 05 的几何：本船约 029.6° 下行，同向目标在本船右前方约 200 m，
        // 本船位于目标正横后大于 22.5° 的扇区内（目标船尾 ±67.5°）
        double cog = 29.6;
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.6).longitude(114.3).cog(cog).build();
        // 目标在本船真方位 cog+40°、约 300 m 处，航向与本船相同
        double bearing = Math.toRadians(cog + 40.0);
        double distM = 300.0;
        double lat2 = 30.6 + distM * Math.cos(bearing) / 111320.0;
        double lon2 = 114.3 + distM * Math.sin(bearing) / (111320.0 * Math.cos(Math.toRadians(30.6)));
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(lat2).longitude(lon2).cog(cog).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.OVERTAKING, result.getEncounterType());
        assertTrue(result.isOwnShipOvertaking());
    }

    @Test
    void testTargetAbeamSameCourseIsCrossing() {
        // 目标在本船正横、同向：双方都不在对方正横后 22.5° 以外的扇区，仍按交叉处理
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0).cog(0.0).build();
        ShipStatus tgt = ShipStatus.builder().id("tgt").latitude(30.0).longitude(114.01).cog(0.0).build();

        EncounterClassificationResult result = classifier.classify(own, tgt);
        assertEquals(EncounterType.CROSSING, result.getEncounterType());
        assertFalse(result.isOwnShipOvertaking());
    }
}
