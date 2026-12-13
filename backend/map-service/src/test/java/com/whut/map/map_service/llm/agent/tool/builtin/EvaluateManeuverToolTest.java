package com.whut.map.map_service.llm.agent.tool.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.ToolCall;
import com.whut.map.map_service.risk.engine.collision.CpaTcpaBatchCalculator;
import com.whut.map.map_service.risk.engine.collision.CpaTcpaEngine;
import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.shared.util.AisProtocolConstants;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvaluateManeuverToolTest {

    @Test
    void speedChangeCannotUseUnavailableOwnShipSpeedAsBaseline() {
        ObjectMapper mapper = new ObjectMapper();
        EvaluateManeuverTool tool = new EvaluateManeuverTool(mapper,
                new CpaTcpaBatchCalculator(new CpaTcpaEngine()));
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0)
                .sog(AisProtocolConstants.SOG_NOT_AVAILABLE_KN).cog(0.0).build();
        ShipStatus target = ShipStatus.builder().id("tgt").latitude(30.001).longitude(114.0)
                .sog(12.0).cog(0.0).build();
        AgentSnapshot snapshot = new AgentSnapshot(1L, null, Map.of(), own, Map.of("tgt", target));
        ToolCall call = new ToolCall("c1", "evaluate_maneuver", mapper.createObjectNode()
                .put("target_id", "tgt").put("maneuver_type", "SPEED_CHANGE").put("magnitude", -2.0));

        var result = tool.execute(call, snapshot).payload();

        assertThat(result.path("status").asText()).isEqualTo("ERROR");
        assertThat(result.path("error_code").asText()).isEqualTo("OWN_SHIP_SPEED_UNAVAILABLE");
    }
    @Test
    void courseChangeCannotUseUnavailableOwnShipCourseAsBaseline() {
        ObjectMapper mapper = new ObjectMapper();
        EvaluateManeuverTool tool = new EvaluateManeuverTool(mapper,
                new CpaTcpaBatchCalculator(new CpaTcpaEngine()));
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0)
                .sog(10.0).cog(AisProtocolConstants.COG_NOT_AVAILABLE_DEG).build();
        ShipStatus target = ShipStatus.builder().id("tgt").latitude(30.001).longitude(114.0)
                .sog(12.0).cog(180.0).build();
        AgentSnapshot snapshot = new AgentSnapshot(1L, null, Map.of(), own, Map.of("tgt", target));
        ToolCall call = new ToolCall("c1", "evaluate_maneuver", mapper.createObjectNode()
                .put("target_id", "tgt").put("maneuver_type", "COURSE_CHANGE").put("magnitude", 30.0));

        var result = tool.execute(call, snapshot).payload();

        assertThat(result.path("status").asText()).isEqualTo("ERROR");
        assertThat(result.path("error_code").asText()).isEqualTo("OWN_SHIP_COURSE_UNAVAILABLE");
    }

    @Test
    void speedChangeWithUnavailableOwnShipCourseReportsInvalidCpa() {
        ObjectMapper mapper = new ObjectMapper();
        EvaluateManeuverTool tool = new EvaluateManeuverTool(mapper,
                new CpaTcpaBatchCalculator(new CpaTcpaEngine()));
        ShipStatus own = ShipStatus.builder().id("own").latitude(30.0).longitude(114.0)
                .sog(10.0).cog(AisProtocolConstants.COG_NOT_AVAILABLE_DEG).build();
        ShipStatus target = ShipStatus.builder().id("tgt").latitude(30.001).longitude(114.0)
                .sog(12.0).cog(180.0).build();
        AgentSnapshot snapshot = new AgentSnapshot(1L, null, Map.of(), own, Map.of("tgt", target));
        ToolCall call = new ToolCall("c1", "evaluate_maneuver", mapper.createObjectNode()
                .put("target_id", "tgt").put("maneuver_type", "SPEED_CHANGE").put("magnitude", -2.0));

        var result = tool.execute(call, snapshot).payload();

        assertThat(result.path("status").asText()).isEqualTo("OK");
        assertThat(result.path("after").path("cpa_valid").asBoolean()).isFalse();
    }
}
