package com.whut.map.map_service.llm.agent.advisory;

import com.whut.map.map_service.llm.agent.AgentLoopOrchestrator;
import com.whut.map.map_service.llm.agent.AgentLoopResult;
import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.tool.AgentToolNames;
import com.whut.map.map_service.llm.client.LlmTaskType;
import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.llm.context.RiskContextHolder;
import com.whut.map.map_service.llm.dto.LlmRiskContext;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.transport.RiskStreamPublisher;
import com.whut.map.map_service.risk.transport.SseEventFactory;
import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.shared.dto.sse.AdvisoryActionType;
import com.whut.map.map_service.shared.dto.sse.AdvisoryPayload;
import com.whut.map.map_service.shared.dto.sse.AdvisoryStatus;
import com.whut.map.map_service.shared.dto.sse.AdvisoryUrgency;
import com.whut.map.map_service.shared.dto.sse.RecommendedAction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规则备用提示与撤回在 AdvisoryService 中的验收测试。
 * 契约见 docs/reliability/advisory-renewal-and-fallback.md §3、§4。
 */
@ExtendWith(MockitoExtension.class)
class AdvisoryFallbackAndWithdrawalTest {

    @Mock
    private AgentLoopOrchestrator orchestrator;
    @Mock
    private AdvisoryPromptBuilder promptBuilder;
    @Mock
    private AdvisoryOutputParser outputParser;
    @Mock
    private RiskStreamPublisher riskStreamPublisher;
    @Mock
    private SseEventFactory sseEventFactory;
    @Mock
    private RiskContextHolder riskContextHolder;

    private LlmProperties llmProperties;
    private AdvisoryService service;

    private static final ExecutorService SYNC_EXECUTOR = new AbstractExecutorService() {
        @Override public void execute(Runnable command) { command.run(); }
        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    };

    private static final ExecutorService REJECTING_EXECUTOR = new AbstractExecutorService() {
        @Override public void execute(Runnable command) { throw new RejectedExecutionException("full"); }
        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    };

    @BeforeEach
    void setUp() {
        llmProperties = new LlmProperties();
        llmProperties.getAdvisory().setMaxIterations(5);
        llmProperties.getAdvisory().setMaxSnapshotVersionLag(5);
        llmProperties.getAdvisory().setValidSeconds(120);
        llmProperties.getAdvisory().setFallbackEnabled(true);
        llmProperties.getAdvisory().setFallbackValidSeconds(150);
        llmProperties.getAdvisory().setRenewalEnabled(true);
        service = newService(SYNC_EXECUTOR);

        lenient().when(promptBuilder.build(any())).thenReturn(List.of());
        lenient().when(sseEventFactory.generateEventId()).thenReturn("evt-1");
        lenient().when(riskContextHolder.getVersion()).thenReturn(10L);
    }

    // ---- 规则备用提示 ----

    @Test
    void maxIterationsPublishesErrorThenFallback() {
        stubLoop(AgentLoopResult.maxIterationsExceeded(5, 5));

        AtomicReference<Set<String>> covered = new AtomicReference<>();
        Instant before = Instant.now();
        service.onAdvisoryTrigger(snapshot(), covered::set);

        InOrder order = inOrder(riskStreamPublisher);
        order.verify(riskStreamPublisher).publishError(eq("ADVISORY_MAX_ITERATIONS_EXCEEDED"), any(), any());
        ArgumentCaptor<AdvisoryPayload> captor = ArgumentCaptor.forClass(AdvisoryPayload.class);
        order.verify(riskStreamPublisher).publishAdvisory(captor.capture());

        AdvisoryPayload fallback = captor.getValue();
        assertThat(fallback.getProvider()).isEqualTo("fallback");
        assertThat(fallback.getStatus()).isEqualTo(AdvisoryStatus.ACTIVE);
        assertThat(fallback.getAffectedTargets()).containsExactly("t1");
        assertThat(fallback.getRiskLevel()).isEqualTo(RiskLevel.ALARM);
        assertThat(fallback.getSnapshotVersion()).isEqualTo(10L);
        assertThat(fallback.getSummary()).startsWith("规则备用提示");
        assertThat(lastEvidence(fallback))
                .startsWith("[source: rule_fallback]").contains("ADVISORY_MAX_ITERATIONS_EXCEEDED");
        Duration validity = Duration.between(Instant.parse(fallback.getTimestamp()), Instant.parse(fallback.getValidUntil()));
        assertThat(validity).isEqualTo(Duration.ofSeconds(150));
        assertThat(Instant.parse(fallback.getTimestamp())).isAfterOrEqualTo(before.minusSeconds(1));
        // 备用提示不算 Agent 覆盖：tracker 继续退避重试。
        assertThat(covered.get()).isEmpty();
    }

    @Test
    void providerFailureFallbackNamesProviderErrorCode() {
        stubLoop(AgentLoopResult.providerFailed("LLM_TIMEOUT", "timeout", null));

        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        verify(riskStreamPublisher).publishError(eq("LLM_TIMEOUT"), any(), any());
        assertThat(lastEvidence(capturedAdvisories(1).get(0))).contains("LLM_TIMEOUT");
    }

    @Test
    void toolFailureFallbackNamesRequestFailedCode() {
        stubLoop(AgentLoopResult.toolFailed("c1", "get_target_detail", "boom", null));

        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        verify(riskStreamPublisher).publishError(eq("LLM_REQUEST_FAILED"), any(), any());
        AdvisoryPayload fallback = capturedAdvisories(1).get(0);
        assertThat(fallback.getProvider()).isEqualTo("fallback");
        assertThat(lastEvidence(fallback)).contains("LLM_REQUEST_FAILED");
    }

    @Test
    void schemaFailureFallsBack() {
        stubLoop(AgentLoopResult.completed("guessed", 1, 0));

        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        verify(riskStreamPublisher).publishError(eq("ADVISORY_SCHEMA_FAILED"), any(), any());
        assertThat(lastEvidence(capturedAdvisories(1).get(0)))
                .contains("ADVISORY_SCHEMA_FAILED");
    }

    @Test
    void cogMismatchFallsBack() {
        stubLoop(AgentLoopResult.completed("text", 3, 2, null, "zhipu", List.of(AgentToolNames.GET_RISK_SNAPSHOT)));
        RecommendedAction action = RecommendedAction.builder()
                .type(AdvisoryActionType.MONITOR).description("保持监控").urgency(AdvisoryUrgency.LOW).build();
        when(outputParser.parse(eq("text"), any())).thenReturn(new AdvisoryOutputParser.ParsedAdvisory(
                "摘要", List.of("t1"), action, List.of("本船当前航向296.0°")));

        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        verify(riskStreamPublisher).publishError(eq("ADVISORY_COG_MISMATCH"), any(), any());
        AdvisoryPayload fallback = capturedAdvisories(1).get(0);
        assertThat(fallback.getProvider()).isEqualTo("fallback");
        assertThat(lastEvidence(fallback)).contains("ADVISORY_COG_MISMATCH");
    }

    @Test
    void executorRejectionFallsBackSynchronously() {
        AdvisoryService rejecting = newService(REJECTING_EXECUTOR);

        AtomicReference<Set<String>> covered = new AtomicReference<>();
        rejecting.onAdvisoryTrigger(snapshot(), covered::set);

        AdvisoryPayload fallback = capturedAdvisories(1).get(0);
        assertThat(fallback.getProvider()).isEqualTo("fallback");
        assertThat(lastEvidence(fallback)).contains("ADVISORY_EXECUTOR_REJECTED");
        assertThat(covered.get()).isEmpty();
    }

    @Test
    void snapshotLagDiscardDoesNotFallBack() {
        when(riskContextHolder.getVersion()).thenReturn(20L);

        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        verify(riskStreamPublisher, never()).publishAdvisory(any());
        verify(riskStreamPublisher, never()).publishError(any(), any(), any());
    }

    @Test
    void noDangerousTargetMeansErrorOnly() {
        stubLoop(AgentLoopResult.maxIterationsExceeded(5, 5));
        LlmRiskTargetContext calm = LlmRiskTargetContext.builder()
                .targetId("t1").riskLevel(RiskLevel.CAUTION).approaching(false).tcpaSec(100).build();

        service.onAdvisoryTrigger(snapshotOf(calm), ignored -> {});

        verify(riskStreamPublisher).publishError(eq("ADVISORY_MAX_ITERATIONS_EXCEEDED"), any(), any());
        verify(riskStreamPublisher, never()).publishAdvisory(any());
    }

    @Test
    void fallbackDisabledKeepsErrorOnlyBehaviour() {
        llmProperties.getAdvisory().setFallbackEnabled(false);
        stubLoop(AgentLoopResult.maxIterationsExceeded(5, 5));

        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        verify(riskStreamPublisher).publishError(eq("ADVISORY_MAX_ITERATIONS_EXCEEDED"), any(), any());
        verify(riskStreamPublisher, never()).publishAdvisory(any());
    }

    @Test
    void fallbackJoinsTheSupersedesChain() {
        when(orchestrator.run(any(LlmTaskType.class), any(), anyList(), anyInt(), any()))
                .thenReturn(AgentLoopResult.completed("text", 3, 2, null, "zhipu", List.of(AgentToolNames.GET_RISK_SNAPSHOT)))
                .thenReturn(AgentLoopResult.maxIterationsExceeded(5, 5))
                .thenReturn(AgentLoopResult.completed("text", 3, 2, null, "zhipu", List.of(AgentToolNames.GET_RISK_SNAPSHOT)));
        when(outputParser.parse(eq("text"), any())).thenReturn(validParsed());

        service.onAdvisoryTrigger(snapshot(), ignored -> {});
        service.onAdvisoryTrigger(snapshot(), ignored -> {});
        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        List<AdvisoryPayload> payloads = capturedAdvisories(3);
        assertThat(payloads.get(0).getProvider()).isEqualTo("zhipu");
        assertThat(payloads.get(1).getProvider()).isEqualTo("fallback");
        assertThat(payloads.get(1).getSupersedesId()).isEqualTo(payloads.get(0).getAdvisoryId());
        assertThat(payloads.get(2).getSupersedesId()).isEqualTo(payloads.get(1).getAdvisoryId());
    }

    // ---- 撤回 ----

    @Test
    void activeAdvisoryIsWithdrawnWhenNoAffectedTargetRemainsOpen() {
        publishLlmAdvisory();

        service.onOpenEncountersChanged(Set.of());

        List<AdvisoryPayload> payloads = capturedAdvisories(2);
        AdvisoryPayload active = payloads.get(0);
        AdvisoryPayload withdrawn = payloads.get(1);
        assertThat(withdrawn.getStatus()).isEqualTo(AdvisoryStatus.WITHDRAWN);
        assertThat(withdrawn.getAdvisoryId()).isEqualTo(active.getAdvisoryId());
        assertThat(withdrawn.getSupersedesId()).isNull();
        assertThat(withdrawn.getValidUntil()).isEqualTo(withdrawn.getTimestamp());
        assertThat(withdrawn.getAffectedTargets()).containsExactlyElementsOf(active.getAffectedTargets());
        assertThat(withdrawn.getProvider()).isEqualTo(active.getProvider());
        assertThat(withdrawn.getSnapshotVersion()).isEqualTo(active.getSnapshotVersion());
        assertThat(withdrawn.getSummary()).startsWith("建议已撤回");
        assertThat(withdrawn.getRecommendedAction()).isNotNull();
        assertThat(withdrawn.getRecommendedAction().getType()).isEqualTo(AdvisoryActionType.MONITOR);
        assertThat(withdrawn.getEvidenceItems()).isEmpty();

        // 已撤回后不再重复撤回。
        service.onOpenEncountersChanged(Set.of());
        verify(riskStreamPublisher, times(2)).publishAdvisory(any());
    }

    @Test
    void advisoryWithAnOpenTargetIsKept() {
        publishLlmAdvisory();

        service.onOpenEncountersChanged(Set.of("t1"));

        verify(riskStreamPublisher, times(1)).publishAdvisory(any());
    }

    @Test
    void fallbackAdvisoryCanBeWithdrawnToo() {
        stubLoop(AgentLoopResult.maxIterationsExceeded(5, 5));
        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        service.onOpenEncountersChanged(Set.of("other"));

        List<AdvisoryPayload> payloads = capturedAdvisories(2);
        assertThat(payloads.get(1).getStatus()).isEqualTo(AdvisoryStatus.WITHDRAWN);
        assertThat(payloads.get(1).getAdvisoryId()).isEqualTo(payloads.get(0).getAdvisoryId());
        assertThat(payloads.get(1).getProvider()).isEqualTo("fallback");
    }

    @Test
    void expiredAdvisoryIsNotWithdrawn() {
        llmProperties.getAdvisory().setValidSeconds(0);
        publishLlmAdvisory();

        service.onOpenEncountersChanged(Set.of());

        verify(riskStreamPublisher, times(1)).publishAdvisory(any());
    }

    @Test
    void withdrawalDisabledWithRenewalSwitch() {
        llmProperties.getAdvisory().setRenewalEnabled(false);
        publishLlmAdvisory();

        service.onOpenEncountersChanged(Set.of());

        verify(riskStreamPublisher, times(1)).publishAdvisory(any());
    }

    @Test
    void advisoryAfterWithdrawalSupersedesNothing() {
        stubLoop(AgentLoopResult.completed("text", 3, 2, null, "zhipu", List.of(AgentToolNames.GET_RISK_SNAPSHOT)));
        when(outputParser.parse(eq("text"), any())).thenReturn(validParsed());

        service.onAdvisoryTrigger(snapshot(), ignored -> {});
        service.onOpenEncountersChanged(Set.of());
        service.onAdvisoryTrigger(snapshot(), ignored -> {});

        List<AdvisoryPayload> payloads = capturedAdvisories(3);
        assertThat(payloads.get(1).getStatus()).isEqualTo(AdvisoryStatus.WITHDRAWN);
        assertThat(payloads.get(2).getStatus()).isEqualTo(AdvisoryStatus.ACTIVE);
        assertThat(payloads.get(2).getSupersedesId()).isNull();
    }

    // ---- helpers ----

    private AdvisoryService newService(ExecutorService executor) {
        return new AdvisoryService(
                orchestrator, promptBuilder, outputParser, riskStreamPublisher,
                sseEventFactory, riskContextHolder, llmProperties, executor);
    }

    private void stubLoop(AgentLoopResult result) {
        when(orchestrator.run(any(LlmTaskType.class), any(), anyList(), anyInt(), any())).thenReturn(result);
    }

    private void publishLlmAdvisory() {
        stubLoop(AgentLoopResult.completed("text", 3, 2, null, "zhipu", List.of(AgentToolNames.GET_RISK_SNAPSHOT)));
        when(outputParser.parse(eq("text"), any())).thenReturn(validParsed());
        service.onAdvisoryTrigger(snapshot(), ignored -> {});
    }

    private List<AdvisoryPayload> capturedAdvisories(int expected) {
        ArgumentCaptor<AdvisoryPayload> captor = ArgumentCaptor.forClass(AdvisoryPayload.class);
        verify(riskStreamPublisher, times(expected)).publishAdvisory(captor.capture());
        return captor.getAllValues();
    }

    private static String lastEvidence(AdvisoryPayload payload) {
        List<String> items = payload.getEvidenceItems();
        assertThat(items).isNotEmpty();
        return items.get(items.size() - 1);
    }

    private static AdvisoryOutputParser.ParsedAdvisory validParsed() {
        RecommendedAction action = RecommendedAction.builder()
                .type(AdvisoryActionType.COURSE_CHANGE).description("右转").urgency(AdvisoryUrgency.IMMEDIATE).build();
        return new AdvisoryOutputParser.ParsedAdvisory("摘要", List.of("t1"), action, List.of("DCPA 0.1 nm"));
    }

    private static AgentSnapshot snapshot() {
        return snapshotOf(LlmRiskTargetContext.builder()
                .targetId("t1").riskLevel(RiskLevel.ALARM).encounterType(EncounterType.HEAD_ON)
                .relativeBearingDeg(2.0).approaching(true).dcpaNm(0.1).tcpaSec(100).build());
    }

    private static AgentSnapshot snapshotOf(LlmRiskTargetContext... targets) {
        LlmRiskOwnShipContext own = LlmRiskOwnShipContext.builder().id("own").cog(29.6).sog(8.0).build();
        return new AgentSnapshot(10L,
                LlmRiskContext.builder().targets(List.of(targets)).ownShip(own).build(), Map.of());
    }
}
