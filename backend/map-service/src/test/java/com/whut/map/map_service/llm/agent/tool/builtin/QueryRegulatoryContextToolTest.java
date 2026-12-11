package com.whut.map.map_service.llm.agent.tool.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.ToolCall;
import com.whut.map.map_service.llm.agent.graph.GraphQueryPort;
import com.whut.map.map_service.llm.agent.graph.MemoryGraphLoader;
import com.whut.map.map_service.llm.agent.graph.waterway.NavigationModeThresholds;
import com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport;
import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.llm.dto.LlmRiskContext;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.risk.engine.encounter.EncounterClassificationResult;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import com.whut.map.map_service.tracking.store.TargetDerivedSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport.SCENARIO05_LAT;
import static com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport.SCENARIO05_LON;
import static org.assertj.core.api.Assertions.assertThat;

class QueryRegulatoryContextToolTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final GraphQueryPort GRAPH = new MemoryGraphLoader(
            MAPPER, new DefaultResourceLoader(), new LlmProperties()).graphQueryPort();

    private final QueryRegulatoryContextTool tool = new QueryRegulatoryContextTool(
            MAPPER, GRAPH, WaterwayTestSupport.wuhanTable(), NavigationModeThresholds.DEFAULT);

    private static AgentSnapshot snapshot(double ownLat, double ownLon, double ownCog,
                                          double tgtLat, double tgtLon, double tgtCog,
                                          EncounterType type, OwnShipRole role) {
        LlmRiskContext ctx = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own")
                        .latitude(ownLat).longitude(ownLon).cog(ownCog).sog(8.0).build())
                .targets(List.of(LlmRiskTargetContext.builder().targetId("t1")
                        .latitude(tgtLat).longitude(tgtLon).courseDeg(tgtCog)
                        .encounterType(type).ownShipRole(role).build()))
                .build();
        EncounterClassificationResult enc = EncounterClassificationResult.builder()
                .targetId("t1").encounterType(type).relativeBearingDeg(5.0)
                .ownShipOvertaking(type == EncounterType.OVERTAKING && role == OwnShipRole.GIVE_WAY).build();
        enc.setOwnShipRole(role);
        TargetDerivedSnapshot derived = new TargetDerivedSnapshot("t1", null, null, null, enc, null);
        return new AgentSnapshot(3L, ctx, Map.of("t1", derived));
    }

    private ObjectNode run(AgentSnapshot snapshot) {
        ObjectNode args = MAPPER.createObjectNode().put("target_id", "t1");
        return tool.execute(new ToolCall("c1", "query_regulatory_context", args), snapshot).payload();
    }

    private static List<String> ruleIds(ObjectNode payload) {
        List<String> ids = new ArrayList<>();
        payload.get("rules").forEach(r -> ids.add(r.get("rule_id").asText()));
        return ids;
    }

    @Test
    void scenario05HeadOnUsesInlandRulesAndDownboundIsStandOn() {
        // 风险引擎按 COLREGS 判为对遇、双方行动；内河规则下本船（下行）为被让路船
        double[] tgt = WaterwayTestSupport.offset(SCENARIO05_LAT, SCENARIO05_LON, 30.0, 1500.0);
        ObjectNode payload = run(snapshot(SCENARIO05_LAT, SCENARIO05_LON, 29.6, tgt[0], tgt[1], 209.6,
                EncounterType.HEAD_ON, OwnShipRole.MUTUAL_ACTION));

        assertThat(payload.get("status").asText()).isEqualTo("OK");
        assertThat(payload.get("regime").asText()).isEqualTo("CN_INLAND");
        assertThat(payload.get("own_ship_role").asText()).isEqualTo("STAND_ON");
        assertThat(payload.get("waterway").get("inland_situation").asText()).isEqualTo("HEAD_ON_ALONG_FAIRWAY");
        assertThat(payload.get("waterway").get("reach_id").asText()).isIn("W26", "W27", "W28");
        assertThat(payload.get("waterway").get("own_navigation_mode").asText()).isEqualTo("DOWNBOUND");
        assertThat(ruleIds(payload)).contains("inland-10", "inland-44").noneMatch(id -> id.startsWith("rule-"));
        assertThat(payload.toString()).doesNotContain("COLREGS 1972");
    }

    @Test
    void ownShipOvertakingInInlandWatersGivesWay() {
        double[] tgt = WaterwayTestSupport.offset(SCENARIO05_LAT, SCENARIO05_LON, 60.0, 400.0);
        ObjectNode payload = run(snapshot(SCENARIO05_LAT, SCENARIO05_LON, 29.6, tgt[0], tgt[1], 29.6,
                EncounterType.OVERTAKING, OwnShipRole.GIVE_WAY));

        assertThat(payload.get("regime").asText()).isEqualTo("CN_INLAND");
        assertThat(payload.get("own_ship_role").asText()).isEqualTo("GIVE_WAY");
        assertThat(ruleIds(payload)).contains("inland-11");
    }

    @Test
    void positionOutsideReachTableKeepsColregs() {
        ObjectNode payload = run(snapshot(31.0, 122.5, 0.0, 31.01, 122.5, 180.0,
                EncounterType.HEAD_ON, OwnShipRole.MUTUAL_ACTION));

        assertThat(payload.get("regime").asText()).isEqualTo("COLREGS");
        assertThat(payload.get("own_ship_role").asText()).isEqualTo("MUTUAL_ACTION");
        assertThat(payload.has("waterway")).isFalse();
        assertThat(ruleIds(payload)).contains("rule-14");
    }

    @Test
    void ownShipWithoutPositionKeepsColregs() {
        ObjectNode payload = run(snapshot(0.0, 0.0, 0.0, 0.0, 0.0, 180.0,
                EncounterType.HEAD_ON, OwnShipRole.MUTUAL_ACTION));
        assertThat(payload.get("regime").asText()).isEqualTo("COLREGS");
    }
}
