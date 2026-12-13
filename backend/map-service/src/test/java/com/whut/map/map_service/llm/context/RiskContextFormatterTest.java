package com.whut.map.map_service.llm.context;

import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.llm.dto.LlmRiskContext;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.llm.dto.LlmRiskWeatherContext;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RiskContextFormatterTest {

    @Test
    void formatsOnlyNonSafeTargetsInRiskOrderAndAppliesTopN() {
        LlmProperties properties = new LlmProperties();
        properties.setChatContextMaxTargets(2);
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder()
                        .id("own-1")
                        .longitude(120.1234)
                        .latitude(30.5678)
                        .sog(12.3)
                        .cog(87.6)
                        .build())
                .targets(List.of(
                        target("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false),
                        target("warning-2", RiskLevel.WARNING, 0.9, 0.4, 240, true),
                        target("alarm-1", RiskLevel.ALARM, 1.1, 0.2, 120, true),
                        target("warning-1", RiskLevel.WARNING, 0.3, 0.5, 300, true)
                ))
                .build();

        String summary = formatter.formatSummary(context, Instant.parse("2026-04-04T10:30:00Z"));

        assertThat(summary)
                .contains("【当前态势】更新时间: 2026-04-04T10:30:00Z")
                .contains("本船 ID: own-1")
                .contains("目标船 alarm-1: 风险等级 ALARM")
                .contains("目标船 warning-1: 风险等级 WARNING")
                .doesNotContain("safe-1")
                .doesNotContain("warning-2")
                .contains("共追踪 4 艘目标船，展示 2 艘，未展示 2 艘。");
        assertThat(summary.indexOf("alarm-1")).isLessThan(summary.indexOf("warning-1"));
    }

    @Test
    void formatSelectedTargetsReturnsDetailedInfoIncludingSafeTargets() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder()
                        .id("own-1")
                        .longitude(120.1234)
                        .latitude(30.5678)
                        .sog(12.3)
                        .cog(87.6)
                        .build())
                .targets(List.of(
                        detailedTarget("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false,
                                121.0, 31.0, 10.0, 180.0, null),
                        detailedTarget("warning-1", RiskLevel.WARNING, 0.9, 0.4, 240, true,
                                121.5, 31.5, 8.0, 45.0, "目标船正从右舷接近")
                ))
                .build();

        String result = formatter.formatSelectedTargets(context,
                List.of("safe-1", "warning-1"),
                Instant.parse("2026-04-04T10:30:00Z"));

        assertThat(result)
                .contains("【选中目标详情】更新时间: 2026-04-04T10:30:00Z")
                .contains("本船 ID: own-1")
                .contains("目标船 safe-1: 风险等级 SAFE")
                .contains("目标船 warning-1: 风险等级 WARNING")
                .contains("位置: (121.5000, 31.5000)")
                .contains("航速: 8.0节")
                .contains("航向: 45.0°")
                .contains("说明: 目标船正从右舷接近")
                .contains("共选中 2 艘，匹配 2 艘。");
        assertThat(result.indexOf("safe-1")).isLessThan(result.indexOf("warning-1"));
    }

    @Test
    void formatSelectedTargetsSkipsUnmatchedIdsAndReturnsNullWhenNoneMatch() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(target("target-1", RiskLevel.WARNING, 1.0, 0.5, 200, true)))
                .build();

        String partial = formatter.formatSelectedTargets(context,
                List.of("target-1", "nonexistent"),
                Instant.now());
        assertThat(partial)
                .contains("目标船 target-1")
                .doesNotContain("nonexistent")
                .contains("共选中 2 艘，匹配 1 艘。");

        String none = formatter.formatSelectedTargets(context,
                List.of("nonexistent"),
                Instant.now());
        assertThat(none).isNull();
    }

    @Test
    void formatSelectedTargetsReturnsNullForEmptyOrNullInput() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(target("target-1", RiskLevel.WARNING, 1.0, 0.5, 200, true)))
                .build();

        assertThat(formatter.formatSelectedTargets(context, List.of(), Instant.now())).isNull();
        assertThat(formatter.formatSelectedTargets(context, null, Instant.now())).isNull();
        assertThat(formatter.formatSelectedTargets(null, List.of("target-1"), Instant.now())).isNull();
    }

    @Test
    void returnsNullWhenNoVisibleTargetsExist() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(target("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false)))
                .build();

        assertThat(formatter.formatSummary(context, Instant.parse("2026-04-09T10:00:00Z")))
                .contains("【当前态势】更新时间: 2026-04-09T10:00:00Z")
                .contains("当前无非SAFE目标船，全部目标船风险等级均为 SAFE。")
                .contains("共追踪 1 艘目标船，展示 0 艘，未展示 1 艘。");
    }

    @Test
    void formatSummaryReturnsExplicitZeroTargetsWhenNoneTracked() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of())
                .build();

        assertThat(formatter.formatSummary(context, Instant.parse("2026-04-09T10:05:00Z")))
                .contains("【当前态势】更新时间: 2026-04-09T10:05:00Z")
                .contains("当前未追踪到目标船。")
                .contains("共追踪 0 艘目标船，展示 0 艘，未展示 0 艘。");
    }

    @Test
    void formatConsolidatedIncludesSummaryAndSelectedTargetsWithoutDuplication() {
        LlmProperties properties = new LlmProperties();
        properties.setChatContextMaxTargets(2);
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder()
                        .id("own-1")
                        .longitude(120.1234)
                        .latitude(30.5678)
                        .sog(12.3)
                        .cog(87.6)
                        .build())
                .targets(List.of(
                        detailedTarget("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false,
                                121.0, 31.0, 10.0, 180.0, null),
                        detailedTarget("warning-2", RiskLevel.WARNING, 0.9, 0.4, 240, true,
                                121.2, 31.2, 8.0, 90.0, null),
                        detailedTarget("alarm-1", RiskLevel.ALARM, 1.1, 0.2, 120, true,
                                121.5, 31.5, 9.0, 45.0, "目标船正从右舷接近"),
                        detailedTarget("warning-1", RiskLevel.WARNING, 0.3, 0.5, 300, true,
                                121.8, 31.8, 7.5, 135.0, null)
                ))
                .build();

        String result = formatter.formatConsolidated(
                context,
                List.of("alarm-1", "safe-1"),
                Instant.parse("2026-04-09T10:30:00Z"));

        assertThat(result)
                .contains("【当前态势】更新时间: 2026-04-09T10:30:00Z")
                .contains("目标船 alarm-1: 风险等级 ALARM")
                .contains("位置: (121.5000, 31.5000)")
                .contains("说明: 目标船正从右舷接近")
                .contains("目标船 warning-1: 风险等级 WARNING")
                .contains("【用户关注目标】")
                .contains("目标船 safe-1: 风险等级 SAFE")
                .contains("共追踪 4 艘目标船，当前注入 3 艘，未注入 1 艘。");
        assertThat(countOccurrences(result, "目标船 alarm-1:")).isEqualTo(1);
    }

    @Test
    void formatConsolidatedStillShowsSelectedTargetWhenAllTargetsAreSafe() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(
                        detailedTarget("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false,
                                121.0, 31.0, 10.0, 180.0, null)
                ))
                .build();

        String result = formatter.formatConsolidated(
                context,
                List.of("safe-1"),
                Instant.parse("2026-04-09T10:35:00Z"));

        assertThat(result)
                .contains("当前无非SAFE目标船，全部目标船风险等级均为 SAFE。")
                .contains("【用户关注目标】")
                .contains("目标船 safe-1: 风险等级 SAFE")
                .contains("共追踪 1 艘目标船，当前注入 1 艘，未注入 0 艘。");
    }

    @Test
    void formatConsolidatedInjectsExplanationTextForSelectedNonSafeTarget() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        ExplanationCache explanationCache = new ExplanationCache();
        explanationCache.refreshTargetState(Set.of("warning-1"), Set.of("warning-1"), Map.of("warning-1", RiskLevel.WARNING), Instant.parse("2026-04-09T10:00:00Z"));
        explanationCache.putActive(com.whut.map.map_service.shared.dto.sse.ExplanationPayload.builder()
                .eventId("e1").targetId("warning-1").riskLevel("WARNING")
                .provider("gemini").text("建议右转避让。").timestamp("2026-04-09T11:00:00Z").build());

        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(
                        detailedTarget("warning-1", RiskLevel.WARNING, 0.9, 0.4, 240, true,
                                121.2, 31.2, 8.0, 90.0, null)
                ))
                .build();

        String result = formatter.formatConsolidated(
                context,
                List.of("warning-1"),
                Instant.parse("2026-04-09T10:40:00Z"),
                explanationCache);

        assertThat(result)
                .contains("目标船 warning-1: 风险等级 WARNING")
                .contains("（AI 解释，生成于 2026-04-09T11:00:00Z）：建议右转避让。");
    }

    @Test
    void formatConsolidatedDoesNotInjectExplanationForSafeTarget() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        ExplanationCache explanationCache = new ExplanationCache();
        explanationCache.refreshTargetState(Set.of("safe-1"), Set.of(), Map.of("safe-1", RiskLevel.SAFE), Instant.parse("2026-04-09T10:00:00Z"));

        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(
                        detailedTarget("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false,
                                121.0, 31.0, 10.0, 180.0, null)
                ))
                .build();

        String result = formatter.formatConsolidated(
                context,
                List.of("safe-1"),
                Instant.parse("2026-04-09T10:45:00Z"),
                explanationCache);

        assertThat(result)
                .contains("目标船 safe-1: 风险等级 SAFE")
                .doesNotContain("AI 解释");
    }

    @Test
    void formatSummaryAppendsWeatherSegmentForFog() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskWeatherContext weather = LlmRiskWeatherContext.builder()
                .weatherCode("FOG")
                .visibilityNm(0.8)
                .activeAlerts(List.of("LOW_VISIBILITY"))
                .build();
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").sog(0).cog(0).build())
                .targets(List.of())
                .weather(weather)
                .build();

        String summary = formatter.formatSummary(context, Instant.now());

        assertThat(summary).contains("能见度 0.8 nm");
        assertThat(summary).contains("FOG");
    }

    @Test
    void formatSummaryOmitsWeatherSegmentForClearWithNoAlerts() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskWeatherContext weather = LlmRiskWeatherContext.builder()
                .weatherCode("CLEAR")
                .visibilityNm(10.0)
                .activeAlerts(List.of())
                .build();
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").sog(0).cog(0).build())
                .targets(List.of())
                .weather(weather)
                .build();

        String summary = formatter.formatSummary(context, Instant.now());

        assertThat(summary).doesNotContain("当前气象");
    }

    @Test
    void formatSummaryOmitsWeatherSegmentWhenWeatherIsNull() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").sog(0).cog(0).build())
                .targets(List.of())
                .weather(null)
                .build();

        String summary = formatter.formatSummary(context, Instant.now());

        assertThat(summary).doesNotContain("当前气象");
    }

    @Test
    void formatSummaryAppendsStrongCurrentSuffix() {
        LlmProperties properties = new LlmProperties();
        RiskContextFormatter formatter = new RiskContextFormatter(properties);
        LlmRiskWeatherContext weather = LlmRiskWeatherContext.builder()
                .weatherCode("RAIN")
                .surfaceCurrentSpeedKn(3.0)
                .surfaceCurrentSetDeg(90)
                .activeAlerts(List.of("STRONG_CURRENT_SET"))
                .build();
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").sog(0).cog(0).build())
                .targets(List.of())
                .weather(weather)
                .build();

        String summary = formatter.formatSummary(context, Instant.now());

        assertThat(summary).contains("（流场偏移较强）");
    }

    @Test
    void formatSummaryShowsUndeterminableTargetWithDataNote() {
        RiskContextFormatter formatter = new RiskContextFormatter(new LlmProperties());
        LlmRiskTargetContext undeterminable = target("nodata-1", RiskLevel.SAFE, 0.5, 0.5, 0, false);
        undeterminable.setRiskDeterminable(false);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(
                        target("safe-1", RiskLevel.SAFE, 3.0, 2.5, 500, false),
                        undeterminable))
                .build();

        String summary = formatter.formatSummary(context, Instant.parse("2026-04-09T10:00:00Z"));

        String nodataLine = summary.lines()
                .filter(line -> line.contains("nodata-1"))
                .findFirst()
                .orElseThrow();
        assertThat(nodataLine)
                .startsWith("目标船 nodata-1: 风险无法判断")
                .contains("不代表安全")
                .contains("现距 0.50海里")
                .doesNotContain("风险等级")
                .doesNotContain("SAFE")
                .doesNotContain("TCPA 0")
                .doesNotContain("DCPA 0")
                .doesNotContain("秒")
                .doesNotContain("未接近")
                .doesNotContain("正在接近");
        assertThat(summary)
                .doesNotContain("safe-1")
                .doesNotContain("全部目标船风险等级均为 SAFE")
                .contains("共追踪 2 艘目标船，展示 1 艘，未展示 1 艘。");
    }

    @Test
    void formatSelectedTargetsOmitsMotionNumbersForUndeterminableTarget() {
        RiskContextFormatter formatter = new RiskContextFormatter(new LlmProperties());
        LlmRiskTargetContext undeterminable = target("nodata-2", RiskLevel.SAFE, 0.8, 0.8, 0, false);
        undeterminable.setRiskDeterminable(false);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(undeterminable))
                .build();

        String text = formatter.formatSelectedTargets(
                context, List.of("nodata-2"), Instant.parse("2026-04-09T10:00:00Z"));

        String nodataLine = text.lines()
                .filter(line -> line.contains("nodata-2"))
                .findFirst()
                .orElseThrow();
        assertThat(nodataLine)
                .startsWith("目标船 nodata-2: 风险无法判断")
                .contains("现距 0.80海里")
                .doesNotContain("风险等级")
                .doesNotContain("秒")
                .doesNotContain("未接近")
                .doesNotContain("正在接近")
                .doesNotContain("节")
                .contains("位置:");
    }

    @Test
    void formatResolvedExplanationsOmitsMotionNumbersForUndeterminableCurrentTarget() {
        RiskContextFormatter formatter = new RiskContextFormatter(new LlmProperties());
        LlmRiskTargetContext undeterminable = target("nodata-3", RiskLevel.SAFE, 1.2, 1.2, 0, false);
        undeterminable.setRiskDeterminable(false);
        LlmRiskContext context = LlmRiskContext.builder()
                .ownShip(LlmRiskOwnShipContext.builder().id("own-1").build())
                .targets(List.of(undeterminable))
                .build();

        String text = formatter.formatResolvedExplanations(
                context,
                new ExplanationCache(),
                List.of(new com.whut.map.map_service.llm.service.SelectedExplanationRef("nodata-3", "e-old")));

        String stateLine = text.lines()
                .filter(line -> line.startsWith("目标当前状态"))
                .findFirst()
                .orElseThrow();
        assertThat(stateLine)
                .contains("风险无法判断")
                .contains("现距 1.20海里")
                .doesNotContain("风险等级")
                .doesNotContain("秒");
    }

    private LlmRiskTargetContext target(
            String targetId,
            RiskLevel riskLevel,
            double currentDistanceNm,
            double dcpaNm,
            double tcpaSec,
            boolean approaching
    ) {
        return LlmRiskTargetContext.builder()
                .targetId(targetId)
                .riskLevel(riskLevel)
                .currentDistanceNm(currentDistanceNm)
                .dcpaNm(dcpaNm)
                .tcpaSec(tcpaSec)
                .approaching(approaching)
                .build();
    }

    private LlmRiskTargetContext detailedTarget(
            String targetId,
            RiskLevel riskLevel,
            double currentDistanceNm,
            double dcpaNm,
            double tcpaSec,
            boolean approaching,
            double longitude,
            double latitude,
            double speedKn,
            double courseDeg,
            String ruleExplanation
    ) {
        return LlmRiskTargetContext.builder()
                .targetId(targetId)
                .riskLevel(riskLevel)
                .currentDistanceNm(currentDistanceNm)
                .dcpaNm(dcpaNm)
                .tcpaSec(tcpaSec)
                .approaching(approaching)
                .longitude(longitude)
                .latitude(latitude)
                .speedKn(speedKn)
                .courseDeg(courseDeg)
                .ruleExplanation(ruleExplanation)
                .build();
    }

    private int countOccurrences(String text, String pattern) {
        int count = 0;
        int fromIndex = 0;
        while ((fromIndex = text.indexOf(pattern, fromIndex)) >= 0) {
            count++;
            fromIndex += pattern.length();
        }
        return count;
    }
}
