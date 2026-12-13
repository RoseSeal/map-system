package com.whut.map.map_service.llm.agent.trigger;

import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.AgentSnapshotFactory;
import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.llm.dto.LlmRiskContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.shared.domain.RiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 到期续发与撤回通知的验收测试。契约见 docs/reliability/advisory-renewal-and-fallback.md §2。
 * 时间轴：valid-seconds=120，renewal-lead-seconds=20，retry-initial-seconds=30，encounter-clear-seconds=30。
 */
class AdvisoryRenewalTest {

    private final MutableClock time = new MutableClock();
    private final LlmProperties props = new LlmProperties();
    private LlmRiskContext current;
    private int calls;
    private Consumer<Set<String>> completion;
    private final List<Set<String>> openNotifications = new ArrayList<>();

    private final AgentSnapshotFactory factory = new AgentSnapshotFactory(null, null, null, null) {
        @Override
        public AgentSnapshot build() {
            return new AgentSnapshot(1L, current, Map.of());
        }
    };

    @BeforeEach
    void setUp() {
        props.getAdvisory().setEnabled(true);
        props.getAdvisory().setValidSeconds(120);
        props.getAdvisory().setRenewalEnabled(true);
        props.getAdvisory().setRenewalLeadSeconds(20);
    }

    @Test
    void codeDefaultsKeepMechanismsOff() {
        LlmProperties.Advisory defaults = new LlmProperties().getAdvisory();
        assertThat(defaults.isRenewalEnabled()).isFalse();
        assertThat(defaults.getRenewalLeadSeconds()).isEqualTo(20);
        assertThat(defaults.isFallbackEnabled()).isFalse();
        assertThat(defaults.getFallbackValidSeconds()).isEqualTo(150);
    }

    @Test
    void coveredEncounterIsRenewedLeadSecondsBeforeExpiry() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 99;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(1);

        time.seconds = 100;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(2);

        // 续发成功后，新的到期时间从完成时刻起算：100 + 120 - 20 = 200。
        completion.accept(Set.of("a"));
        time.seconds = 199;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(2);

        time.seconds = 200;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(3);
    }

    @Test
    void renewalIsNotRepeatedWhileGenerationIsRunning() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 100;
        update(tracker, target("a", RiskLevel.WARNING));
        time.seconds = 101;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(2);
    }

    @Test
    void failedRenewalBacksOffInsteadOfRetryingEveryFrame() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 100;
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of());
        assertThat(calls).isEqualTo(2);

        time.seconds = 101;
        update(tracker, target("a", RiskLevel.WARNING));
        time.seconds = 129;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(2);

        time.seconds = 130;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(3);
    }

    @Test
    void encounterNoLongerDangerousIsNotRenewed() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 90;
        update(tracker, target("a", RiskLevel.SAFE));
        time.seconds = 100;
        update(tracker, target("a", RiskLevel.SAFE));
        time.seconds = 110;
        update(tracker, target("a", RiskLevel.SAFE));

        assertThat(calls).isEqualTo(1);
    }

    @Test
    void lowerLevelAfterCoverageIsStillRenewed() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.ALARM));
        completion.accept(Set.of("a"));

        time.seconds = 60;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(1);

        time.seconds = 100;
        update(tracker, target("a", RiskLevel.WARNING));
        assertThat(calls).isEqualTo(2);
    }

    @Test
    void renewalDisabledKeepsAdr016Behaviour() {
        props.getAdvisory().setRenewalEnabled(false);
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        for (long t : new long[]{100, 120, 200, 400}) {
            time.seconds = t;
            update(tracker, target("a", RiskLevel.WARNING));
        }
        assertThat(calls).isEqualTo(1);
    }

    @Test
    void clearedEncounterNotifiesRemainingOpenTargets() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING), target("b", RiskLevel.WARNING));
        completion.accept(Set.of("a", "b"));
        assertThat(openNotifications).isEmpty();

        time.seconds = 10;
        update(tracker, target("a", RiskLevel.SAFE), target("b", RiskLevel.WARNING));
        time.seconds = 39;
        update(tracker, target("a", RiskLevel.SAFE), target("b", RiskLevel.WARNING));
        assertThat(openNotifications).isEmpty();

        time.seconds = 40;
        update(tracker, target("a", RiskLevel.SAFE), target("b", RiskLevel.WARNING));
        assertThat(openNotifications).containsExactly(Set.of("b"));

        // 无移除时不重复通知。
        time.seconds = 41;
        update(tracker, target("a", RiskLevel.SAFE), target("b", RiskLevel.WARNING));
        assertThat(openNotifications).hasSize(1);
    }

    @Test
    void evictedTargetAlsoNotifiesAndGenerationDoesNotSuppressIt() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        // 生成尚未完成时目标从上下文中消失。
        update(tracker);

        assertThat(openNotifications).containsExactly(Set.of());
    }

    @Test
    void noNotificationWhenRenewalDisabled() {
        props.getAdvisory().setRenewalEnabled(false);
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));
        update(tracker);

        assertThat(openNotifications).isEmpty();
    }

    @Test
    void undeterminableTargetKeepsEncounterOpenAndDoesNotWithdraw() {
        // 航速/航向数据缺失时风险无法判断：会遇不进入清除计时，也不发撤回通知。
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 10;
        update(tracker, undeterminable("a"));
        time.seconds = 100;
        update(tracker, undeterminable("a"));

        assertThat(openNotifications).isEmpty();
    }

    @Test
    void encounterClearsOnlyAfterDeterminableSafeForClearSeconds() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 10;
        update(tracker, undeterminable("a"));
        // 数据恢复且确认 SAFE 后才开始 30 秒清除计时。
        time.seconds = 50;
        update(tracker, target("a", RiskLevel.SAFE));
        time.seconds = 79;
        update(tracker, target("a", RiskLevel.SAFE));
        assertThat(openNotifications).isEmpty();

        time.seconds = 80;
        update(tracker, target("a", RiskLevel.SAFE));
        assertThat(openNotifications).containsExactly(Set.of());
    }

    @Test
    void undeterminableGapRestartsClearCountdown() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, target("a", RiskLevel.WARNING));
        completion.accept(Set.of("a"));

        time.seconds = 5;
        update(tracker, target("a", RiskLevel.SAFE));
        time.seconds = 10;
        update(tracker, undeterminable("a"));
        // 数据中断期间已超过 30 秒，恢复 SAFE 后仍要重新计满才清除。
        time.seconds = 60;
        update(tracker, target("a", RiskLevel.SAFE));
        time.seconds = 89;
        update(tracker, target("a", RiskLevel.SAFE));
        assertThat(openNotifications).isEmpty();

        time.seconds = 90;
        update(tracker, target("a", RiskLevel.SAFE));
        assertThat(openNotifications).containsExactly(Set.of());
    }

    @Test
    void undeterminableTargetWithoutEncounterOpensNone() {
        SceneRiskStateTracker tracker = tracker();
        update(tracker, undeterminable("a"));

        assertThat(calls).isZero();
        assertThat(openNotifications).isEmpty();
    }

    // ---- helpers ----

    private static LlmRiskTargetContext undeterminable(String id) {
        return LlmRiskTargetContext.builder()
                .targetId(id)
                .riskLevel(RiskLevel.SAFE)
                .approaching(false)
                .tcpaSec(0)
                .riskDeterminable(false)
                .build();
    }

    private SceneRiskStateTracker tracker() {
        AdvisoryTriggerPort port = new AdvisoryTriggerPort() {
            @Override
            public void onAdvisoryTrigger(AgentSnapshot snapshot, Consumer<Set<String>> onComplete) {
                calls++;
                completion = onComplete;
            }

            @Override
            public void onOpenEncountersChanged(Set<String> openTargetIds) {
                openNotifications.add(Set.copyOf(openTargetIds));
            }
        };
        return new SceneRiskStateTracker(props, factory,
                new StaticListableBeanFactory(Map.of("port", port)).getBeanProvider(AdvisoryTriggerPort.class),
                time);
    }

    private static LlmRiskTargetContext target(String id, RiskLevel risk) {
        return LlmRiskTargetContext.builder()
                .targetId(id)
                .riskLevel(risk)
                .approaching(risk != RiskLevel.SAFE)
                .tcpaSec(risk == RiskLevel.SAFE ? 400 : 200)
                .build();
    }

    private void update(SceneRiskStateTracker tracker, LlmRiskTargetContext... targets) {
        current = LlmRiskContext.builder().targets(List.of(targets)).build();
        tracker.onSceneUpdate(current);
    }

    private static final class MutableClock extends Clock {
        long seconds;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochSecond(seconds);
        }
    }
}
