package com.whut.map.map_service.shared.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class GeoUtilsTest {

    @Test
    void convertsMetersToNmAndBack() {
        assertThat(GeoUtils.metersToNm(1852.0)).isEqualTo(1.0);
        assertThat(GeoUtils.nmToMeters(1.0)).isEqualTo(1852.0);
    }

    @Test
    void distanceByXyIsZeroForSamePoint() {
        assertThat(GeoUtils.distanceMetersByXY(30.0, 120.0, 30.0, 120.0)).isZero();
    }

    // 武汉长江段附近（约 30.6°N、114.3°E）。经度远离 0°，旧 toXY 的缺陷在这里最明显。
    private static final double WUHAN_LAT = 30.6;
    private static final double WUHAN_LON = 114.3;
    private static final double METERS_PER_DEG_LAT = 111320.0;

    @Test
    void localXyOfPointDueNorthHasNoEastComponent() {
        double[] xy = GeoUtils.toLocalXY(WUHAN_LAT, WUHAN_LON, WUHAN_LAT + 1000.0 / METERS_PER_DEG_LAT, WUHAN_LON);

        assertThat(xy[0]).isCloseTo(0.0, within(1e-6));
        assertThat(xy[1]).isCloseTo(1000.0, within(1e-6));
    }

    @Test
    void localXyOfPointDueEastHasNoNorthComponent() {
        double dLon = 1000.0 / (Math.cos(Math.toRadians(WUHAN_LAT)) * METERS_PER_DEG_LAT);
        double[] xy = GeoUtils.toLocalXY(WUHAN_LAT, WUHAN_LON, WUHAN_LAT, WUHAN_LON + dLon);

        assertThat(xy[0]).isCloseTo(1000.0, within(1e-6));
        assertThat(xy[1]).isCloseTo(0.0, within(1e-6));
    }

    @Test
    void distanceToPointOneKilometreNorthIsOneKilometre() {
        // 旧实现在此处给出约 1.42 km
        double lat2 = WUHAN_LAT + 1000.0 / METERS_PER_DEG_LAT;

        assertThat(GeoUtils.distanceMetersByXY(WUHAN_LAT, WUHAN_LON, lat2, WUHAN_LON))
                .isCloseTo(1000.0, within(0.01));
        assertThat(GeoUtils.trueBearing(WUHAN_LAT, WUHAN_LON, lat2, WUHAN_LON))
                .isCloseTo(0.0, within(1e-6));
    }

    @Test
    void distanceIsSymmetric() {
        double d1 = GeoUtils.distanceMetersByXY(WUHAN_LAT, WUHAN_LON, 30.61, 114.32);
        double d2 = GeoUtils.distanceMetersByXY(30.61, 114.32, WUHAN_LAT, WUHAN_LON);

        assertThat(d1).isCloseTo(d2, within(1e-9));
    }

    @Test
    void displaceThenLocalXyRoundTrips() {
        double[][] offsets = {{0, 1000}, {1000, 0}, {-700, 300}, {250, -1800}};
        for (double[] o : offsets) {
            double[] latLon = GeoUtils.displace(WUHAN_LAT, WUHAN_LON, o[0], o[1]);
            double[] xy = GeoUtils.toLocalXY(WUHAN_LAT, WUHAN_LON, latLon[0], latLon[1]);

            assertThat(xy[0]).isCloseTo(o[0], within(1e-6));
            assertThat(xy[1]).isCloseTo(o[1], within(1e-6));
        }
    }

    @Test
    void distanceMatchesDisplacedOffset() {
        double[] latLon = GeoUtils.displace(WUHAN_LAT, WUHAN_LON, 600.0, 800.0);

        // 距离按两点平均纬度计算，与以起点为参考的位移有极小差别
        assertThat(GeoUtils.distanceMetersByXY(WUHAN_LAT, WUHAN_LON, latLon[0], latLon[1]))
                .isCloseTo(1000.0, within(0.5));
    }

    @Test
    void displaceZeroReturnsSame() {
        double[] res = GeoUtils.displace(30.0, 120.0, 0, 0);
        assertThat(res[0]).isEqualTo(30.0);
        assertThat(res[1]).isEqualTo(120.0);
    }

    @Test
    void displaceEastIncreasesLongitude() {
        double[] res = GeoUtils.displace(30.0, 120.0, 1000, 0);
        assertThat(res[0]).isEqualTo(30.0);
        assertThat(res[1]).isGreaterThan(120.0);
    }

    @Test
    void displaceNorthIncreasesLatitude() {
        double[] res = GeoUtils.displace(30.0, 120.0, 0, 1000);
        assertThat(res[0]).isGreaterThan(30.0);
        assertThat(res[1]).isEqualTo(120.0);
    }

    @Test
    void testAngleDifference() {
        assertThat(GeoUtils.angleDifference(10, 350)).isEqualTo(20.0);
        assertThat(GeoUtils.angleDifference(0, 180)).isEqualTo(180.0);
        assertThat(GeoUtils.angleDifference(90, 90)).isEqualTo(0.0);
        assertThat(GeoUtils.angleDifference(0, 270)).isEqualTo(90.0);
        assertThat(GeoUtils.angleDifference(350, 10)).isEqualTo(20.0);
    }
}

