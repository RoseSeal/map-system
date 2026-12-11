package com.whut.map.map_service.llm.agent.graph;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则库加载与查询：COLREGS 行为保持不变，内河体系按内河态势与本船角色匹配。
 */
class MemoryGraphLoaderTest {

    private static GraphQueryPort load(String inlandPath) {
        LlmProperties props = new LlmProperties();
        props.getGraph().setInlandResourcePath(inlandPath);
        return new MemoryGraphLoader(new ObjectMapper(), new DefaultResourceLoader(), props).graphQueryPort();
    }

    private static final GraphQueryPort GRAPH = load("classpath:regulations/cn-inland-rules.json");

    private static List<String> ruleIds(RegulatoryContext ctx) {
        return ctx.rules().stream().map(Rule::ruleId).toList();
    }

    private static List<String> actionIds(RegulatoryContext ctx) {
        return ctx.recommendedActions().stream().map(ManeuverAction::actionId).toList();
    }

    private static RegulatoryContext inland(InlandSituation situation, OwnShipRole role) {
        return GRAPH.findRegulatoryContext(new RegulatoryQuery(
                null, role, null, VisibilityCondition.OPEN_VISIBILITY, RuleRegime.CN_INLAND, situation));
    }

    @Test
    void colregsHeadOnIsUnchanged() {
        RegulatoryContext ctx = GRAPH.findRegulatoryContext(new RegulatoryQuery(
                EncounterType.HEAD_ON, OwnShipRole.MUTUAL_ACTION, null, VisibilityCondition.OPEN_VISIBILITY));
        assertThat(ruleIds(ctx)).containsExactly("rule-4", "rule-5", "rule-6", "rule-7", "rule-8", "rule-11", "rule-14");
        assertThat(ruleIds(ctx)).noneMatch(id -> id.startsWith("inland") || id.startsWith("yangtze"));
        assertThat(actionIds(ctx)).contains("alter-course-starboard");
    }

    @Test
    void colregsOvertakingGiveWayNoLongerRecommendsMaintainingCourse() {
        RegulatoryContext giveWay = GRAPH.findRegulatoryContext(new RegulatoryQuery(
                EncounterType.OVERTAKING, OwnShipRole.GIVE_WAY, null, VisibilityCondition.OPEN_VISIBILITY));
        assertThat(ruleIds(giveWay)).contains("rule-13", "rule-16");
        assertThat(actionIds(giveWay)).doesNotContain("maintain-course-and-speed");

        RegulatoryContext standOn = GRAPH.findRegulatoryContext(new RegulatoryQuery(
                EncounterType.OVERTAKING, OwnShipRole.STAND_ON, null, VisibilityCondition.OPEN_VISIBILITY));
        assertThat(actionIds(standOn)).contains("maintain-course-and-speed");
    }

    @Test
    void inlandHeadOnUpboundGivesWayWithoutColregsStarboardTurn() {
        RegulatoryContext ctx = inland(InlandSituation.HEAD_ON_ALONG_FAIRWAY, OwnShipRole.GIVE_WAY);
        assertThat(ruleIds(ctx)).containsExactly("inland-3", "inland-8", "inland-9", "inland-10", "inland-43", "inland-44");
        assertThat(actionIds(ctx)).contains("inland-upbound-give-way", "inland-answer-meeting-signal")
                .doesNotContain("alter-course-starboard", "inland-downbound-meeting-signal");
        assertThat(ctx.rules()).allMatch(r -> r.sourceCitation().contains("内河避碰规则"));
        assertThat(ctx.limitations()).contains(MemoryGraphAdapter.YANGTZE_2025_NOT_EVALUATED);
    }

    @Test
    void inlandHeadOnDownboundSoundsMeetingSignalAndAssists() {
        RegulatoryContext ctx = inland(InlandSituation.HEAD_ON_ALONG_FAIRWAY, OwnShipRole.STAND_ON);
        assertThat(actionIds(ctx)).contains("inland-downbound-meeting-signal", "inland-assist-give-way")
                .doesNotContain("inland-upbound-give-way", "maintain-course-and-speed");
    }

    @Test
    void inlandOvertakingRequiresSignalAndConsent() {
        RegulatoryContext ctx = inland(InlandSituation.OVERTAKING, OwnShipRole.GIVE_WAY);
        assertThat(ruleIds(ctx)).contains("inland-11");
        assertThat(actionIds(ctx)).contains("inland-overtaking-signal-and-consent", "inland-keep-clear-of-overtaken");
        assertThat(ctx.limitations()).contains("overtaking_consent_not_observable_in_ais");
    }

    @Test
    void inlandCrossingAndSameDirection() {
        assertThat(ruleIds(inland(InlandSituation.CROSSING_RIVER_VS_ALONG_FAIRWAY, OwnShipRole.GIVE_WAY)))
                .contains("inland-12").doesNotContain("inland-10");
        RegulatoryContext same = inland(InlandSituation.SAME_DIRECTION_ALONG_FAIRWAY, OwnShipRole.NOT_APPLICABLE);
        assertThat(ruleIds(same)).containsExactly("inland-3", "inland-13");
    }

    @Test
    void inlandUndeterminedIsInsufficient() {
        RegulatoryContext ctx = inland(InlandSituation.UNDETERMINED, OwnShipRole.UNKNOWN);
        assertThat(ctx.rules()).isEmpty();
        assertThat(ctx.limitations()).contains("insufficient_classification_input");
    }

    @Test
    void restrictedVisibilityAddsInlandRule23() {
        RegulatoryContext ctx = GRAPH.findRegulatoryContext(new RegulatoryQuery(
                null, OwnShipRole.GIVE_WAY, null, VisibilityCondition.RESTRICTED_VISIBILITY,
                RuleRegime.CN_INLAND, InlandSituation.OVERTAKING));
        assertThat(ruleIds(ctx)).contains("inland-23");
    }

    @Test
    void blankInlandPathLoadsColregsOnly() {
        GraphQueryPort colregsOnly = load("");
        RegulatoryContext ctx = colregsOnly.findRegulatoryContext(new RegulatoryQuery(
                null, OwnShipRole.GIVE_WAY, null, VisibilityCondition.OPEN_VISIBILITY,
                RuleRegime.CN_INLAND, InlandSituation.OVERTAKING));
        assertThat(ctx.rules()).isEmpty();
    }
}
