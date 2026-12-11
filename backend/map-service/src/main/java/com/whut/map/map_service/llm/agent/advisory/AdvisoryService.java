package com.whut.map.map_service.llm.agent.advisory;

import com.whut.map.map_service.llm.agent.AgentLoopOrchestrator;
import com.whut.map.map_service.llm.agent.AgentLoopResult;
import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.ToolResult;
import com.whut.map.map_service.llm.agent.graph.waterway.NavigationModeThresholds;
import com.whut.map.map_service.llm.agent.graph.waterway.WaterwayReachTable;
import com.whut.map.map_service.llm.client.LlmTaskType;
import com.whut.map.map_service.llm.agent.trigger.AdvisoryTriggerPort;
import com.whut.map.map_service.llm.agent.tool.AgentToolNames;
import com.whut.map.map_service.llm.config.LlmExecutorConfig;
import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.llm.context.RiskContextHolder;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.risk.transport.RiskStreamPublisher;
import com.whut.map.map_service.risk.transport.SseEventFactory;
import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.shared.dto.sse.AdvisoryActionType;
import com.whut.map.map_service.shared.dto.sse.AdvisoryPayload;
import com.whut.map.map_service.shared.dto.sse.AdvisoryScope;
import com.whut.map.map_service.shared.dto.sse.AdvisoryStatus;
import com.whut.map.map_service.shared.dto.sse.AdvisoryUrgency;
import com.whut.map.map_service.shared.dto.sse.RecommendedAction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

@Slf4j
@Component
public class AdvisoryService implements AdvisoryTriggerPort {

    private static final String ADVISORY_SCHEMA_FAILED = "ADVISORY_SCHEMA_FAILED";
    private static final String ADVISORY_MAX_ITERATIONS_EXCEEDED = "ADVISORY_MAX_ITERATIONS_EXCEEDED";
    private static final String ADVISORY_COG_MISMATCH = "ADVISORY_COG_MISMATCH";
    private static final String ADVISORY_EXECUTOR_REJECTED = "ADVISORY_EXECUTOR_REJECTED";
    private static final String ADVISORY_INTERNAL_ERROR = "ADVISORY_INTERNAL_ERROR";
    private static final String LLM_REQUEST_FAILED = "LLM_REQUEST_FAILED";
    private static final String FALLBACK_PROVIDER = "fallback";
    private static final Pattern HISTORICAL_CASE_SOURCE =
            Pattern.compile("\\[source:\\s*historical_case\\]", Pattern.CASE_INSENSITIVE);

    private final AgentLoopOrchestrator orchestrator;
    private final AdvisoryPromptBuilder promptBuilder;
    private final AdvisoryOutputParser outputParser;
    private final RiskStreamPublisher riskStreamPublisher;
    private final SseEventFactory sseEventFactory;
    private final RiskContextHolder riskContextHolder;
    private final LlmProperties llmProperties;
    private final ExecutorService llmExecutor;

    private final AtomicReference<String> lastAdvisoryId = new AtomicReference<>(null);

    /** 分河段下行方位表：规则备用提示据此在内河河段改用《内河避碰规则》。未注入时按 COLREGS。 */
    private WaterwayReachTable waterwayReachTable;
    private NavigationModeThresholds navigationModeThresholds = NavigationModeThresholds.DEFAULT;

    /** ADR-018 §4.1: most recently published ACTIVE advisory payload (model or fallback). */
    private final AtomicReference<AdvisoryPayload> currentActiveAdvisory = new AtomicReference<>(null);

    /** ADR-018 §4: serializes advisory publication / withdrawal and the shared ID reference updates. */
    private final Object publishLock = new Object();

    public AdvisoryService(
            AgentLoopOrchestrator orchestrator,
            AdvisoryPromptBuilder promptBuilder,
            AdvisoryOutputParser outputParser,
            RiskStreamPublisher riskStreamPublisher,
            SseEventFactory sseEventFactory,
            RiskContextHolder riskContextHolder,
            LlmProperties llmProperties,
            @Qualifier(LlmExecutorConfig.LLM_EXECUTOR) ExecutorService llmExecutor
    ) {
        this.orchestrator = orchestrator;
        this.promptBuilder = promptBuilder;
        this.outputParser = outputParser;
        this.riskStreamPublisher = riskStreamPublisher;
        this.sseEventFactory = sseEventFactory;
        this.riskContextHolder = riskContextHolder;
        this.llmProperties = llmProperties;
        this.llmExecutor = llmExecutor;
    }

    @Autowired(required = false)
    public void setWaterwayReachTable(WaterwayReachTable waterwayReachTable) {
        this.waterwayReachTable = waterwayReachTable;
    }

    @Autowired(required = false)
    public void setNavigationModeThresholds(NavigationModeThresholds navigationModeThresholds) {
        if (navigationModeThresholds != null) {
            this.navigationModeThresholds = navigationModeThresholds;
        }
    }

    @Override
    public void onAdvisoryTrigger(AgentSnapshot snapshot, Consumer<Set<String>> onComplete) {
        try {
            llmExecutor.execute(() -> generate(snapshot, onComplete));
        } catch (RejectedExecutionException e) {
            log.warn("Advisory executor rejected task; releasing generating flag");
            // ADR-018 §4.2: synchronous fallback on the calling thread; the callback must still be released.
            publishFallback(snapshot, ADVISORY_EXECUTOR_REJECTED);
            onComplete.accept(Set.of());
        }
    }

    /**
     * ADR-018 §4.3: withdraw the current advisory when none of its affected targets
     * remain in open encounters. Publication and withdrawal are serialized by
     * {@link #publishLock} so a concurrent publish is never wiped by a withdrawal.
     */
    @Override
    public void onOpenEncountersChanged(Set<String> openTargetIds) {
        if (!llmProperties.getAdvisory().isRenewalEnabled()) {
            return;
        }
        String withdrawnId = null;
        synchronized (publishLock) {
            AdvisoryPayload current = currentActiveAdvisory.get();
            if (current == null) {
                return;
            }
            Instant now = Instant.now();
            if (!now.isBefore(Instant.parse(current.getValidUntil()))) {
                // §4.3 step 2: already expired, no withdrawal is sent.
                return;
            }
            List<String> affected = current.getAffectedTargets();
            if (affected != null && affected.stream().anyMatch(openTargetIds::contains)) {
                // §4.3 step 3: an affected target is still open, keep the advisory.
                return;
            }
            if (!currentActiveAdvisory.compareAndSet(current, null)) {
                // §4.3 step 4: a concurrent publish replaced the current advisory.
                return;
            }
            lastAdvisoryId.compareAndSet(current.getAdvisoryId(), null);
            riskStreamPublisher.publishAdvisory(buildWithdrawnPayload(current, now));
            withdrawnId = current.getAdvisoryId();
        }
        log.info("Advisory withdrawn: id={} reason=RISK_CLEARED", withdrawnId);
    }

    private void generate(AgentSnapshot snapshot, Consumer<Set<String>> onComplete) {
        Set<String> coveredTargets = Set.of();
        try {
            LlmProperties.Advisory config = llmProperties.getAdvisory();

            Long currentVersion = riskContextHolder.getVersion();
            if (currentVersion != null) {
                long lag = currentVersion - snapshot.snapshotVersion();
                if (lag > config.getMaxSnapshotVersionLag()) {
                    log.info("Advisory discarded: snapshot lag {} > threshold {}", lag, config.getMaxSnapshotVersionLag());
                    return;
                }
            }

            var initialMessages = promptBuilder.build(snapshot);
            AgentLoopResult loopResult = orchestrator.run(
                    LlmTaskType.AGENT,
                    snapshot,
                    initialMessages,
                    config.getMaxIterations(),
                    com.whut.map.map_service.llm.agent.AgentStepSink.NOOP);

            switch (loopResult) {
                case AgentLoopResult.Completed completed -> {
                    if (completed.toolCallCount() == 0) {
                        log.warn("Advisory schema failure: LLM returned final text without calling any tools");
                        publishSchemaFailed();
                        publishFallback(snapshot, ADVISORY_SCHEMA_FAILED);
                        return;
                    }
                    AdvisoryOutputParser.ParsedAdvisory parsed = outputParser.parse(completed.finalText(), snapshot);
                    if (parsed == null) {
                        log.warn("Advisory schema failure: output parser returned null");
                        publishSchemaFailed();
                        publishFallback(snapshot, ADVISORY_SCHEMA_FAILED);
                        return;
                    }
                    if (!hydrologyEvidenceHasToolSource(parsed, completed)) {
                        log.warn("Advisory schema failure: hydrology evidence appeared without hydrology tool call");
                        publishSchemaFailed();
                        publishFallback(snapshot, ADVISORY_SCHEMA_FAILED);
                        return;
                    }
                    if (!historicalCaseEvidenceGrounded(parsed, completed)) {
                        log.warn("Advisory schema failure: historical case evidence was not grounded in retrieved cases");
                        publishSchemaFailed();
                        publishFallback(snapshot, ADVISORY_SCHEMA_FAILED);
                        return;
                    }
                    AdvisoryCogValidator.Result cogCheck = AdvisoryCogValidator.validate(snapshot, parsed);
                    if (!cogCheck.accepted()) {
                        log.warn(
                                "Advisory discarded: field={} claimed_cog={} reference_cog={} reason={}",
                                cogCheck.field(),
                                cogCheck.claimedCog(),
                                cogCheck.referenceCog(),
                                cogCheck.reason()
                        );
                        riskStreamPublisher.publishError(
                                ADVISORY_COG_MISMATCH,
                                "Advisory generation failed: " + cogCheck.reason(),
                                null
                        );
                        publishFallback(snapshot, ADVISORY_COG_MISMATCH);
                        return;
                    }
                    publishAdvisory(snapshot, parsed, config, completed.provider());
                    coveredTargets = Set.copyOf(parsed.affectedTargets());
                }
                case AgentLoopResult.MaxIterationsExceeded exceeded -> {
                    log.warn("Advisory loop exceeded max iterations ({}), discarding", exceeded.iterations());
                    publishMaxIterationsExceeded(exceeded.iterations());
                    publishFallback(snapshot, ADVISORY_MAX_ITERATIONS_EXCEEDED);
                }
                case AgentLoopResult.ProviderFailed failed -> {
                    log.warn("Advisory provider failed: {} - {}", failed.errorCode(), failed.message());
                    riskStreamPublisher.publishError(failed.errorCode(), failed.message(), null);
                    publishFallback(snapshot, failed.errorCode());
                }
                case AgentLoopResult.ToolFailed failed -> {
                    log.warn("Advisory tool {} failed: {}", failed.toolName(), failed.message());
                    riskStreamPublisher.publishError(LLM_REQUEST_FAILED, "Tool execution failed: " + failed.toolName(), null);
                    publishFallback(snapshot, LLM_REQUEST_FAILED);
                }
            }
        } catch (Exception e) {
            log.error("Unexpected error during advisory generation", e);
            publishFallback(snapshot, ADVISORY_INTERNAL_ERROR);
        } finally {
            onComplete.accept(coveredTargets);
        }
    }

    private void publishAdvisory(
            AgentSnapshot snapshot,
            AdvisoryOutputParser.ParsedAdvisory parsed,
            LlmProperties.Advisory config,
            String provider
    ) {
        String advisoryId;
        String prevId;
        AdvisoryPayload payload;
        // ADR-018 §4: ID chain update, active-advisory reference and the actual SSE
        // publish are serialized so a concurrent withdrawal cannot clear this ID.
        synchronized (publishLock) {
            advisoryId = UUID.randomUUID().toString();
            prevId = lastAdvisoryId.get();

            Instant now = Instant.now();
            String validUntil = now.plus(config.getValidSeconds(), ChronoUnit.SECONDS).toString();

            payload = AdvisoryPayload.builder()
                    .eventId(sseEventFactory.generateEventId())
                    .advisoryId(advisoryId)
                    .riskObjectId(snapshot.riskContext() != null ? snapshotRiskObjectId(snapshot) : null)
                    .snapshotVersion(snapshot.snapshotVersion())
                    .scope(AdvisoryScope.SCENE)
                    .status(AdvisoryStatus.ACTIVE)
                    .supersedesId(prevId)
                    .validUntil(validUntil)
                    .riskLevel(highestRiskLevel(snapshot))
                    .provider(StringUtils.hasText(provider) ? provider : "unknown")
                    .timestamp(now.toString())
                    .summary(parsed.summary())
                    .affectedTargets(parsed.affectedTargets())
                    .recommendedAction(parsed.recommendedAction())
                    .evidenceItems(parsed.evidenceItems())
                    .build();

            riskStreamPublisher.publishAdvisory(payload);
            lastAdvisoryId.set(advisoryId);
            currentActiveAdvisory.set(payload);
        }
        log.info("Advisory published: id={} supersedes={} riskLevel={}", advisoryId, prevId, payload.getRiskLevel());
    }

    /**
     * ADR-018 §4.2: publish the rule-based fallback advisory for the given failure cause.
     * Never touches the covered-target set: fallback advisories do not count as tracker
     * coverage, so the retry backoff keeps running. Exceptions are logged only, so the
     * caller's completion callback is always released.
     */
    private void publishFallback(AgentSnapshot snapshot, String cause) {
        try {
            LlmProperties.Advisory config = llmProperties.getAdvisory();
            if (!config.isFallbackEnabled()) {
                return;
            }
            Optional<AdvisoryOutputParser.ParsedAdvisory> parsedOpt =
                    RuleBasedAdvisoryBuilder.build(snapshot, config.getTcpaThresholdSeconds(), cause,
                            waterwayReachTable, navigationModeThresholds);
            if (parsedOpt.isEmpty()) {
                log.info("Advisory fallback skipped: cause={} reason={}", cause, "NO_DANGEROUS_TARGETS");
                return;
            }
            AdvisoryOutputParser.ParsedAdvisory parsed = parsedOpt.get();
            AdvisoryCogValidator.Result cogCheck = AdvisoryCogValidator.validate(snapshot, parsed);
            if (!cogCheck.accepted()) {
                log.warn("Advisory fallback skipped: cause={} reason={}", cause, "COG_SELF_CHECK_FAILED");
                return;
            }
            issueFallbackAdvisory(snapshot, parsed, config, cause);
        } catch (Exception e) {
            log.warn("Advisory fallback publishing failed: cause={}", cause, e);
        }
    }

    /** ADR-018 §4.2 step 3-4: assemble the fallback payload and publish it under {@link #publishLock}. */
    private void issueFallbackAdvisory(
            AgentSnapshot snapshot,
            AdvisoryOutputParser.ParsedAdvisory parsed,
            LlmProperties.Advisory config,
            String cause
    ) {
        String advisoryId;
        List<String> targets = parsed.affectedTargets();
        synchronized (publishLock) {
            advisoryId = UUID.randomUUID().toString();
            String prevId = lastAdvisoryId.get();

            Instant now = Instant.now();
            AdvisoryPayload payload = AdvisoryPayload.builder()
                    .eventId(sseEventFactory.generateEventId())
                    .advisoryId(advisoryId)
                    .riskObjectId(snapshot.riskContext() != null ? snapshotRiskObjectId(snapshot) : null)
                    .snapshotVersion(snapshot.snapshotVersion())
                    .scope(AdvisoryScope.SCENE)
                    .status(AdvisoryStatus.ACTIVE)
                    .supersedesId(prevId)
                    .validUntil(now.plus(config.getFallbackValidSeconds(), ChronoUnit.SECONDS).toString())
                    .riskLevel(highestRiskLevel(snapshot))
                    .provider(FALLBACK_PROVIDER)
                    .timestamp(now.toString())
                    .summary(parsed.summary())
                    .affectedTargets(targets)
                    .recommendedAction(parsed.recommendedAction())
                    .evidenceItems(parsed.evidenceItems())
                    .build();

            log.info("Advisory fallback issued: id={} cause={} targets={}", advisoryId, cause, targets);
            riskStreamPublisher.publishAdvisory(payload);
            lastAdvisoryId.set(advisoryId);
            currentActiveAdvisory.set(payload);
        }
    }

    /** ADR-018 §4.3 step 5: withdrawal payload reuses the withdrawn advisory's identity fields. */
    private AdvisoryPayload buildWithdrawnPayload(AdvisoryPayload current, Instant now) {
        String timestamp = now.toString();
        return AdvisoryPayload.builder()
                .eventId(sseEventFactory.generateEventId())
                .advisoryId(current.getAdvisoryId())
                .riskObjectId(current.getRiskObjectId())
                .snapshotVersion(current.getSnapshotVersion())
                .scope(current.getScope())
                .status(AdvisoryStatus.WITHDRAWN)
                .supersedesId(null)
                .validUntil(timestamp)
                .riskLevel(current.getRiskLevel())
                .provider(current.getProvider())
                .timestamp(timestamp)
                .summary("建议已撤回：相关目标风险已解除。")
                .affectedTargets(current.getAffectedTargets())
                .recommendedAction(RecommendedAction.builder()
                        .type(AdvisoryActionType.MONITOR)
                        .description("原建议已撤回，保持正规瞭望。")
                        .urgency(AdvisoryUrgency.LOW)
                        .build())
                .evidenceItems(List.of())
                .build();
    }

    private void publishSchemaFailed() {
        riskStreamPublisher.publishError(ADVISORY_SCHEMA_FAILED, "Advisory generation failed: schema validation error", null);
    }

    private void publishMaxIterationsExceeded(int iterations) {
        riskStreamPublisher.publishError(
                ADVISORY_MAX_ITERATIONS_EXCEEDED,
                "Advisory generation failed: exceeded max iterations (" + iterations + ")",
                null
        );
    }

    private boolean hydrologyEvidenceHasToolSource(
            AdvisoryOutputParser.ParsedAdvisory parsed,
            AgentLoopResult.Completed completed
    ) {
        boolean hasHydrologyEvidence = parsed.evidenceItems() != null
                && parsed.evidenceItems().stream()
                .filter(Objects::nonNull)
                .map(String::toLowerCase)
                .anyMatch(item -> item.contains("[source: hydrology]"));
        if (!hasHydrologyEvidence) {
            return true;
        }
        return completed.calledToolNames().contains(AgentToolNames.QUERY_BATHYMETRY)
                || completed.calledToolNames().contains(AgentToolNames.EVALUATE_MANEUVER_HYDROLOGY);
    }

    private boolean historicalCaseEvidenceGrounded(
            AdvisoryOutputParser.ParsedAdvisory parsed,
            AgentLoopResult.Completed completed
    ) {
        if (parsed.evidenceItems() == null) {
            return true;
        }
        var historicalEvidence = parsed.evidenceItems().stream()
                .filter(Objects::nonNull)
                .filter(item -> HISTORICAL_CASE_SOURCE.matcher(item).find())
                .toList();
        if (historicalEvidence.isEmpty()) {
            return true;
        }

        Set<String> retrievedCaseIds = new HashSet<>();
        for (ToolResult result : completed.toolResults()) {
            if (!AgentToolNames.QUERY_HISTORICAL_CASE_GRAPH.equals(result.toolName())
                    || !"OK".equalsIgnoreCase(result.payload().path("status").asText())) {
                continue;
            }
            var cases = result.payload().path("cases");
            if (!cases.isArray()) {
                continue;
            }
            for (var caseNode : cases) {
                String caseId = caseNode.path("case_id").asText(null);
                if (caseId != null && !caseId.isBlank()) {
                    retrievedCaseIds.add(caseId.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (retrievedCaseIds.isEmpty()) {
            return false;
        }
        return historicalEvidence.stream()
                .allMatch(item -> retrievedCaseIds.stream().anyMatch(caseId -> containsCaseId(item, caseId)));
    }

    private boolean containsCaseId(String evidence, String caseId) {
        Pattern caseIdPattern = Pattern.compile(
                "(?<![A-Za-z0-9_-])" + Pattern.quote(caseId) + "(?![A-Za-z0-9_-])",
                Pattern.CASE_INSENSITIVE
        );
        return caseIdPattern.matcher(evidence).find();
    }

    private RiskLevel highestRiskLevel(AgentSnapshot snapshot) {
        if (snapshot.riskContext() == null || snapshot.riskContext().getTargets() == null) {
            return RiskLevel.SAFE;
        }
        return snapshot.riskContext().getTargets().stream()
                .map(LlmRiskTargetContext::getRiskLevel)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(RiskLevel.SAFE);
    }

    private String snapshotRiskObjectId(AgentSnapshot snapshot) {
        return "snapshot-" + snapshot.snapshotVersion();
    }
}
