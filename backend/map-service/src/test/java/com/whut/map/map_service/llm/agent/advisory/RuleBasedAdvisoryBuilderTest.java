package com.whut.map.map_service.llm.agent.advisory;

import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.graph.waterway.NavigationModeThresholds;
import com.whut.map.map_service.llm.agent.graph.waterway.WaterwayReachTable;
import com.whut.map.map_service.llm.agent.graph.waterway.WaterwayTestSupport;
import com.whut.map.map_service.llm.dto.LlmRiskContext;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.shared.dto.sse.AdvisoryActionType;
import com.whut.map.map_service.shared.dto.sse.AdvisoryUrgency;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则备用提示生成器的验收测试。契约见 docs/reliability/advisory-renewal-and-fallback.md §3。
 */
class RuleBasedAdvisoryBuilderTest {

    private static final int TCPA_THRESHOLD = 300;
    private static final String CAUSE = "ADVISORY_MAX_ITERATIONS_EXCEEDED";
    /** 与场景 05 统计脚本提取本船航向所用的正则一致：备用提示中不得出现可被提取的航向数值。 */
    private static final Pattern HEADING_VALUE =
            Pattern.compile("(?:航向|COG|cog)\\s*[(（]?\\s*(?:从|为|是|[=:：])?\\s*\\d");

    @Test
    void returnsEmptyWhenContextMissingOrNoDangerousTarget() {
        assertThat(RuleBasedAdvisoryBuilder.build(new AgentSnapshot(1L, null, Map.of()), TCPA_THRESHOLD, CAUSE))
                .isEmpty();
        assertThat(RuleBasedAdvisoryBuilder.build(snapshot(), TCPA_THRESHOLD, CAUSE)).isEmpty();

        LlmRiskTargetContext calm = target("a", RiskLevel.CAUTION, EncounterType.CROSSING, 45.0, 600);
        calm.setApproaching(true);
        assertThat(RuleBasedAdvisoryBuilder.build(snapshot(calm), TCPA_THRESHOLD, CAUSE)).isEmpty();
    }

    @Test
    void headOnUsesRule14AndAlarmIsImmediate() {
        var parsed = build(target("a", RiskLevel.ALARM, EncounterType.HEAD_ON, 2.0, 120));

        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.COURSE_CHANGE);
        assertThat(parsed.recommendedAction().getUrgency()).isEqualTo(AdvisoryUrgency.IMMEDIATE);
        assertThat(parsed.recommendedAction().getDescription()).contains("第14条").contains("右");
    }

    @Test
    void crossingFromStarboardMakesOwnShipGiveWay() {
        var parsed = build(target("a", RiskLevel.WARNING, EncounterType.CROSSING, 45.0, 200));

        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.COURSE_CHANGE);
        assertThat(parsed.recommendedAction().getUrgency()).isEqualTo(AdvisoryUrgency.HIGH);
        assertThat(parsed.recommendedAction().getDescription()).contains("第15").contains("第16条").contains("让路");
    }

    @Test
    void crossingFromPortMakesOwnShipStandOn() {
        var warning = build(target("a", RiskLevel.WARNING, EncounterType.CROSSING, 300.0, 200));
        assertThat(warning.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MAINTAIN_COURSE);
        assertThat(warning.recommendedAction().getDescription()).contains("第17条").contains("直航");

        var alarm = build(target("a", RiskLevel.ALARM, EncounterType.CROSSING, 300.0, 90));
        assertThat(alarm.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MAINTAIN_COURSE);
        assertThat(alarm.recommendedAction().getUrgency()).isEqualTo(AdvisoryUrgency.IMMEDIATE);
        assertThat(alarm.recommendedAction().getDescription()).contains("第17条(b)");
    }

    @Test
    void overtakenOwnShipStandsOnUnderRule13() {
        var parsed = build(target("a", RiskLevel.WARNING, EncounterType.OVERTAKING, 175.0, 250));

        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MAINTAIN_COURSE);
        assertThat(parsed.recommendedAction().getDescription()).contains("第13条").contains("追越");
    }

    @Test
    void overtakingOwnShipGivesWayWhenSnapshotCarriesRole() {
        LlmRiskTargetContext overtaken = target("a", RiskLevel.WARNING, EncounterType.OVERTAKING, 10.0, 250);
        overtaken.setOwnShipRole(OwnShipRole.GIVE_WAY);
        var parsed = build(overtaken);

        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.COURSE_CHANGE);
        assertThat(parsed.recommendedAction().getDescription())
                .contains("本船正在追越").contains("让路").contains("第13条")
                .doesNotContain("右舷交叉");
    }

    @Test
    void unknownGeometryFallsBackToMonitor() {
        var undefined = build(target("a", RiskLevel.WARNING, EncounterType.UNDEFINED, 45.0, 200));
        assertThat(undefined.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MONITOR);
        assertThat(undefined.recommendedAction().getDescription()).contains("第5条").contains("第6条");

        var missing = build(target("a", RiskLevel.WARNING, null, null, 200));
        assertThat(missing.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MONITOR);

        var crossingWithoutBearing = build(target("a", RiskLevel.WARNING, EncounterType.CROSSING, null, 200));
        assertThat(crossingWithoutBearing.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MONITOR);
    }

    @Test
    void approachingCautionBelowTcpaThresholdIsIncludedWithMediumUrgency() {
        LlmRiskTargetContext caution = target("a", RiskLevel.CAUTION, EncounterType.HEAD_ON, 1.0, 299);
        caution.setApproaching(true);

        var parsed = build(caution);

        assertThat(parsed.affectedTargets()).containsExactly("a");
        assertThat(parsed.recommendedAction().getUrgency()).isEqualTo(AdvisoryUrgency.MEDIUM);
    }

    @Test
    void targetsAreOrderedByLevelThenTcpaAndPrimaryDrivesAction() {
        LlmRiskTargetContext safe = target("s", RiskLevel.SAFE, EncounterType.CROSSING, 45.0, 900);
        LlmRiskTargetContext warnLate = target("w2", RiskLevel.WARNING, EncounterType.CROSSING, 300.0, 250);
        LlmRiskTargetContext warnSoon = target("w1", RiskLevel.WARNING, EncounterType.CROSSING, 300.0, 150);
        LlmRiskTargetContext alarm = target("x", RiskLevel.ALARM, EncounterType.HEAD_ON, 1.0, 100);

        var parsed = build(safe, warnLate, warnSoon, alarm);

        assertThat(parsed.affectedTargets()).containsExactly("x", "w1", "w2");
        assertThat(parsed.recommendedAction().getDescription()).contains("x").contains("第14条");
    }

    @Test
    void evidenceComesFromSnapshotAndNamesTheCause() {
        LlmRiskTargetContext a = target("a", RiskLevel.ALARM, EncounterType.HEAD_ON, 2.0, 120);
        a.setDcpaNm(0.123);
        LlmRiskTargetContext b = target("b", RiskLevel.WARNING, EncounterType.CROSSING, 45.0, 240);

        var parsed = build(a, b);

        assertThat(parsed.summary()).startsWith("规则备用提示");
        assertThat(parsed.evidenceItems()).hasSize(3);
        assertThat(parsed.evidenceItems().get(0))
                .startsWith("[source: risk_snapshot]")
                .contains("a").contains("ALARM").contains("0.12").contains("120");
        assertThat(parsed.evidenceItems().get(1)).startsWith("[source: risk_snapshot]").contains("b");
        assertThat(parsed.evidenceItems().get(2)).startsWith("[source: rule_fallback]").contains(CAUSE);
    }

    @Test
    void textCarriesNoHeadingValueAndPassesCogValidation() {
        List<LlmRiskTargetContext> all = new ArrayList<>();
        all.add(target("h", RiskLevel.ALARM, EncounterType.HEAD_ON, 2.0, 100));
        all.add(target("g", RiskLevel.WARNING, EncounterType.CROSSING, 45.0, 150));
        all.add(target("s", RiskLevel.WARNING, EncounterType.CROSSING, 300.0, 160));
        all.add(target("o", RiskLevel.WARNING, EncounterType.OVERTAKING, 175.0, 170));
        all.add(target("u", RiskLevel.WARNING, EncounterType.UNDEFINED, 90.0, 180));

        for (LlmRiskTargetContext primary : all) {
            AgentSnapshot snapshot = snapshotWithCog(29.6, primary);
            var parsed = RuleBasedAdvisoryBuilder.build(snapshot, TCPA_THRESHOLD, CAUSE).orElseThrow();

            List<String> texts = new ArrayList<>();
            texts.add(parsed.summary());
            texts.add(parsed.recommendedAction().getDescription());
            texts.addAll(parsed.evidenceItems());
            for (String text : texts) {
                assertThat(HEADING_VALUE.matcher(text).find()).as(text).isFalse();
            }
            assertThat(AdvisoryCogValidator.validate(snapshot, parsed).accepted()).isTrue();
        }
    }

    // ---- 内河河段：改用《内河避碰规则》 ----

    private static final WaterwayReachTable WUHAN = WaterwayTestSupport.wuhanTable();

    private static AgentSnapshot inlandSnapshot(double ownCog, LlmRiskTargetContext... targets) {
        LlmRiskOwnShipContext own = LlmRiskOwnShipContext.builder().id("own").cog(ownCog).sog(8.0)
                .latitude(WaterwayTestSupport.SCENARIO05_LAT).longitude(WaterwayTestSupport.SCENARIO05_LON).build();
        return new AgentSnapshot(7L,
                LlmRiskContext.builder().targets(List.of(targets)).ownShip(own).build(), Map.of());
    }

    private static LlmRiskTargetContext inlandTarget(String id, RiskLevel level, EncounterType type,
                                                     double bearingFromOwn, double cog) {
        double[] pos = WaterwayTestSupport.offset(
                WaterwayTestSupport.SCENARIO05_LAT, WaterwayTestSupport.SCENARIO05_LON, bearingFromOwn, 800.0);
        LlmRiskTargetContext target = target(id, level, type, 5.0, 150);
        target.setLatitude(pos[0]);
        target.setLongitude(pos[1]);
        target.setCourseDeg(cog);
        return target;
    }

    private static AdvisoryOutputParser.ParsedAdvisory buildInland(AgentSnapshot snapshot) {
        return RuleBasedAdvisoryBuilder.build(snapshot, TCPA_THRESHOLD, CAUSE, WUHAN, NavigationModeThresholds.DEFAULT)
                .orElseThrow();
    }

    @Test
    void inlandHeadOnDownboundOwnShipIsGivenWayUnderInlandRule10() {
        // 场景 05 目标 1：COLREGS 下为对遇、双方右转；内河规则下本船下行，为被让路船
        var parsed = buildInland(inlandSnapshot(29.6,
                inlandTarget("t1", RiskLevel.WARNING, EncounterType.HEAD_ON, 30.0, 209.6)));

        // 内河规则对被让路船不要求保向保速，卡片不应显示“保持航向”
        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.MONITOR);
        assertThat(parsed.recommendedAction().getDescription())
                .contains("内河避碰规则").contains("第十条").contains("会船声号").contains("协助避让")
                .doesNotContain("COLREGS").doesNotContain("向右转向");
        assertThat(parsed.evidenceItems()).anyMatch(e -> e.startsWith("[source: waterway]") && e.contains("对驶相遇"));
    }

    @Test
    void inlandHeadOnUpboundOwnShipGivesWay() {
        var parsed = buildInland(inlandSnapshot(210.0,
                inlandTarget("t1", RiskLevel.WARNING, EncounterType.HEAD_ON, 210.0, 30.0)));

        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.COURSE_CHANGE);
        assertThat(parsed.recommendedAction().getDescription()).contains("上行船应当避让下行船");
    }

    @Test
    void inlandOwnShipOvertakingCitesInlandRule11() {
        LlmRiskTargetContext t2 = inlandTarget("t2", RiskLevel.WARNING, EncounterType.OVERTAKING, 60.0, 29.6);
        t2.setOwnShipRole(OwnShipRole.GIVE_WAY);
        var parsed = buildInland(inlandSnapshot(29.6, t2));

        assertThat(parsed.recommendedAction().getType()).isEqualTo(AdvisoryActionType.COURSE_CHANGE);
        assertThat(parsed.recommendedAction().getDescription())
                .contains("第十一条").contains("取得被追越船同意").doesNotContain("COLREGS");
    }

    @Test
    void inlandAlarmStandOnAddsCloseQuartersRule3() {
        var parsed = buildInland(inlandSnapshot(29.6,
                inlandTarget("t1", RiskLevel.ALARM, EncounterType.HEAD_ON, 30.0, 209.6)));
        assertThat(parsed.recommendedAction().getDescription()).contains("第三条").doesNotContain("第17条");
    }

    @Test
    void withoutReachTableFallbackStaysColregs() {
        var parsed = RuleBasedAdvisoryBuilder.build(inlandSnapshot(29.6,
                inlandTarget("t1", RiskLevel.WARNING, EncounterType.HEAD_ON, 30.0, 209.6)),
                TCPA_THRESHOLD, CAUSE).orElseThrow();
        assertThat(parsed.recommendedAction().getDescription()).contains("COLREGS 第14条");
    }

    @Test
    void inlandTextCarriesNoHeadingValueAndPassesCogValidation() {
        List<LlmRiskTargetContext> all = new ArrayList<>();
        all.add(inlandTarget("a", RiskLevel.ALARM, EncounterType.HEAD_ON, 30.0, 209.6));
        LlmRiskTargetContext overtaken = inlandTarget("b", RiskLevel.WARNING, EncounterType.OVERTAKING, 60.0, 29.6);
        overtaken.setOwnShipRole(OwnShipRole.GIVE_WAY);
        all.add(overtaken);
        all.add(inlandTarget("c", RiskLevel.WARNING, EncounterType.CROSSING, 120.0, 301.0));
        all.add(inlandTarget("d", RiskLevel.WARNING, EncounterType.CROSSING, 120.0, 29.6));
        all.add(inlandTarget("e", RiskLevel.WARNING, EncounterType.CROSSING, 120.0, 75.0));
        LlmRiskTargetContext overtaking = inlandTarget("f", RiskLevel.WARNING, EncounterType.OVERTAKING, 209.6, 29.6);
        overtaking.setOwnShipRole(OwnShipRole.STAND_ON);
        all.add(overtaking);

        for (LlmRiskTargetContext primary : all) {
            AgentSnapshot snapshot = inlandSnapshot(29.6, primary);
            var parsed = buildInland(snapshot);
            List<String> texts = new ArrayList<>();
            texts.add(parsed.summary());
            texts.add(parsed.recommendedAction().getDescription());
            texts.addAll(parsed.evidenceItems());
            for (String text : texts) {
                assertThat(HEADING_VALUE.matcher(text).find()).as(text).isFalse();
                assertThat(text).as(text).doesNotContain("COLREGS");
            }
            assertThat(AdvisoryCogValidator.validate(snapshot, parsed).accepted()).as(primary.getTargetId()).isTrue();
            // 内河规则下任何态势都不给出“保持航向”
            assertThat(parsed.recommendedAction().getType()).as(primary.getTargetId())
                    .isNotEqualTo(AdvisoryActionType.MAINTAIN_COURSE);
        }
    }

    @Test
    void inlandStandOnCasesUseMonitorAction() {
        // 对驶中的下行船、被追越船、顺航道行驶遇横越船：均为被让路船，动作类型为 MONITOR
        LlmRiskTargetContext overtaking = inlandTarget("f", RiskLevel.WARNING, EncounterType.OVERTAKING, 209.6, 29.6);
        overtaking.setOwnShipRole(OwnShipRole.STAND_ON);
        List<LlmRiskTargetContext> standOn = List.of(
                inlandTarget("a", RiskLevel.WARNING, EncounterType.HEAD_ON, 30.0, 209.6),
                overtaking,
                inlandTarget("c", RiskLevel.WARNING, EncounterType.CROSSING, 120.0, 301.0));
        for (LlmRiskTargetContext primary : standOn) {
            var parsed = buildInland(inlandSnapshot(29.6, primary));
            assertThat(parsed.recommendedAction().getType()).as(primary.getTargetId())
                    .isEqualTo(AdvisoryActionType.MONITOR);
            assertThat(parsed.recommendedAction().getDescription()).as(primary.getTargetId())
                    .contains("协助避让").doesNotContain("保向保速");
        }
    }

    // ---- helpers ----

    private static AdvisoryOutputParser.ParsedAdvisory build(LlmRiskTargetContext... targets) {
        Optional<AdvisoryOutputParser.ParsedAdvisory> parsed =
                RuleBasedAdvisoryBuilder.build(snapshot(targets), TCPA_THRESHOLD, CAUSE);
        assertThat(parsed).isPresent();
        return parsed.get();
    }

    private static AgentSnapshot snapshot(LlmRiskTargetContext... targets) {
        return new AgentSnapshot(7L, LlmRiskContext.builder().targets(List.of(targets)).build(), Map.of());
    }

    private static AgentSnapshot snapshotWithCog(double cog, LlmRiskTargetContext... targets) {
        LlmRiskOwnShipContext own = LlmRiskOwnShipContext.builder().id("own").cog(cog).sog(8.0).build();
        return new AgentSnapshot(7L,
                LlmRiskContext.builder().targets(List.of(targets)).ownShip(own).build(), Map.of());
    }

    private static LlmRiskTargetContext target(
            String id, RiskLevel level, EncounterType type, Double bearing, double tcpa) {
        return LlmRiskTargetContext.builder()
                .targetId(id)
                .riskLevel(level)
                .encounterType(type)
                .relativeBearingDeg(bearing)
                .approaching(level != RiskLevel.SAFE)
                .dcpaNm(0.2)
                .tcpaSec(tcpa)
                .currentDistanceNm(1.0)
                .build();
    }
}
