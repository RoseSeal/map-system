package com.whut.map.map_service.llm.agent.graph.waterway;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport.SCENARIO05_LAT;
import static com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport.SCENARIO05_LON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WaterwayReachTableTest {

    private final WaterwayReachTable table = WaterwayTestSupport.wuhanTable();

    @Test
    void loadsAllReachesWithFlags() {
        assertThat(table.reaches()).hasSize(76);
        assertThat(table.reaches().get(0).reachId()).isEqualTo("W01");
        assertThat(table.reaches().get(0).edge()).isTrue();
        assertThat(table.reaches().stream().filter(WaterwayReach::bend).count()).isEqualTo(9);
    }

    @Test
    void scenario05StartLiesInReachesW26ToW28() {
        WaterwayReach reach = table.locate(SCENARIO05_LAT, SCENARIO05_LON).orElseThrow();
        assertThat(reach.reachId()).isIn("W26", "W27", "W28");
        assertThat(reach.downstreamBearingDeg()).isBetween(30.0, 36.0);
    }

    @Test
    void pointOffTheRiverIsNotLocated() {
        // 上海外海、以及距武汉主航迹约 5 km 的陆上点
        assertThat(table.locate(31.0, 122.5)).isEmpty();
        double[] inland = WaterwayTestSupport.offset(SCENARIO05_LAT, SCENARIO05_LON, 300.0, 5000.0);
        assertThat(table.locate(inland[0], inland[1])).isEmpty();
        assertThat(table.locate(0.0, 0.0)).isEmpty();
    }

    @Test
    void navigationModeUsesAngleToDownstreamBearing() {
        NavigationModeThresholds t = NavigationModeThresholds.DEFAULT;
        assertThat(WaterwayReachTable.navigationMode(29.6, 33.9, t)).isEqualTo(NavigationMode.DOWNBOUND);
        assertThat(WaterwayReachTable.navigationMode(209.6, 33.9, t)).isEqualTo(NavigationMode.UPBOUND);
        assertThat(WaterwayReachTable.navigationMode(120.0, 33.9, t)).isEqualTo(NavigationMode.CROSSING_RIVER);
        assertThat(WaterwayReachTable.navigationMode(300.0, 33.9, t)).isEqualTo(NavigationMode.CROSSING_RIVER);
        // 夹角约 41°，介于下行与横越之间
        assertThat(WaterwayReachTable.navigationMode(75.0, 33.9, t)).isEqualTo(NavigationMode.UNDETERMINED);
        assertThat(WaterwayReachTable.navigationMode(360.0, 33.9, t)).isEqualTo(NavigationMode.UNDETERMINED);
    }

    @Test
    void emptyTableLocatesNothing() {
        assertThat(WaterwayReachTable.empty().locate(SCENARIO05_LAT, SCENARIO05_LON)).isEmpty();
    }

    @Test
    void missingColumnIsRejected() {
        String csv = "reach_id,lon_from,lat_from\nW01,114.0,30.0\n";
        assertThatThrownBy(() -> WaterwayReachTable.fromCsv(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), 1500.0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lon_to");
    }
}
