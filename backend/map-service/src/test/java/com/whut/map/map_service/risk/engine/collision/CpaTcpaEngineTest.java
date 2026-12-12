package com.whut.map.map_service.risk.engine.collision;

import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.shared.util.GeoUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class CpaTcpaEngineTest {

    // 武汉长江段附近。经度远离 0°，旧 toXY 在两船纬度不同时会算出约 1 km 的虚假东西向偏移。
    private static final double WUHAN_LAT = 30.6;
    private static final double WUHAN_LON = 114.3;

    private final CpaTcpaEngine engine = new CpaTcpaEngine();

    @Test
    void headOnTargetDueNorthHasZeroCpa() {
        ShipStatus own = ship("own", WUHAN_LAT, WUHAN_LON, 10.0, 0.0);
        double[] north = GeoUtils.displace(WUHAN_LAT, WUHAN_LON, 0.0, 1000.0);
        ShipStatus target = ship("tgt", north[0], north[1], 10.0, 180.0);

        CpaTcpaResult result = engine.calculate(own, target);

        double closingSpeedMs = 2 * 10.0 * GeoUtils.METERS_PER_KNOT;
        assertThat(result.isCpaValid()).isTrue();
        assertThat(result.isApproaching()).isTrue();
        assertThat(result.getCpaDistance()).isCloseTo(0.0, within(1.0));
        assertThat(result.getTcpaTime()).isCloseTo(1000.0 / closingSpeedMs, within(0.5));
    }

    @Test
    void parallelPassingDistanceIsPreservedForTargetToTheNorthEast() {
        // 目标在本船东 300 m、北 2000 m，两船反向平行航行（航向 000 / 180），DCPA 应为横距 300 m
        ShipStatus own = ship("own", WUHAN_LAT, WUHAN_LON, 8.0, 0.0);
        double[] pos = GeoUtils.displace(WUHAN_LAT, WUHAN_LON, 300.0, 2000.0);
        ShipStatus target = ship("tgt", pos[0], pos[1], 8.0, 180.0);

        CpaTcpaResult result = engine.calculate(own, target);

        assertThat(result.getCpaDistance()).isCloseTo(300.0, within(1.0));
    }

    @ParameterizedTest
    @CsvSource({
            "102.3, 12.0",
            "12.0, 102.3"
    })
    void unavailableSogKeepsCurrentDistanceAndInvalidatesCpa(double ownSog, double targetSog) {
        ShipStatus own = ship("own", WUHAN_LAT, WUHAN_LON, ownSog, 0.0);
        double[] north = GeoUtils.displace(WUHAN_LAT, WUHAN_LON, 0.0, 1000.0);
        ShipStatus target = ship("tgt", north[0], north[1], targetSog, 180.0);

        CpaTcpaResult result = engine.calculate(own, target);

        assertThat(result.isCpaValid()).isFalse();
        assertThat(result.isApproaching()).isFalse();
        assertThat(result.getTcpaTime()).isZero();
        assertThat(result.getCpaDistance()).isCloseTo(1000.0, within(1.0));
    }

    private static ShipStatus ship(String id, double lat, double lon, double sog, double cog) {
        return ShipStatus.builder()
                .id(id)
                .latitude(lat).longitude(lon)
                .sog(sog).cog(cog).heading(cog)
                .build();
    }
}
