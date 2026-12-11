package com.whut.map.map_service.llm.agent.advisory;

import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.risk.engine.encounter.EncounterClassificationResult;
import com.whut.map.map_service.risk.engine.encounter.EncounterRoleResolver;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import com.whut.map.map_service.shared.domain.RiskLevel;
import com.whut.map.map_service.shared.dto.sse.AdvisoryActionType;
import com.whut.map.map_service.shared.dto.sse.AdvisoryUrgency;
import com.whut.map.map_service.shared.dto.sse.RecommendedAction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * ADR-018 §3: stateless rule-based advisory generator used as fallback when the
 * agent fails to produce a model advisory. Builds the advisory purely from the
 * trigger snapshot facts and COLREGS rule references; never emits heading,
 * turn-angle or speed values.
 */
public final class RuleBasedAdvisoryBuilder {

    /** EncounterRoleResolver is stateless, so a shared instance is safe here. */
    private static final EncounterRoleResolver ROLE_RESOLVER = new EncounterRoleResolver();

    /** §3.1: level descending, then TCPA ascending, then target ID ascending. */
    private static final Comparator<LlmRiskTargetContext> DANGEROUS_ORDER =
            Comparator.comparingInt((LlmRiskTargetContext target) -> effectiveLevel(target).ordinal()).reversed()
                    .thenComparingDouble(LlmRiskTargetContext::getTcpaSec)
                    .thenComparing(LlmRiskTargetContext::getTargetId, Comparator.nullsFirst(Comparator.naturalOrder()));

    private RuleBasedAdvisoryBuilder() {
    }

    public static Optional<AdvisoryOutputParser.ParsedAdvisory> build(
            AgentSnapshot snapshot, int tcpaThresholdSeconds, String cause) {
        if (snapshot == null || snapshot.riskContext() == null || snapshot.riskContext().getTargets() == null) {
            return Optional.empty();
        }

        List<LlmRiskTargetContext> dangerous = snapshot.riskContext().getTargets().stream()
                .filter(target -> isDangerous(target, tcpaThresholdSeconds))
                .sorted(DANGEROUS_ORDER)
                .toList();
        if (dangerous.isEmpty()) {
            return Optional.empty();
        }

        LlmRiskTargetContext primary = dangerous.get(0);
        List<String> affectedTargets = dangerous.stream()
                .map(LlmRiskTargetContext::getTargetId)
                .toList();

        RecommendedAction action = actionFor(resolveRole(primary), primary);
        List<String> evidenceItems = new ArrayList<>();
        for (LlmRiskTargetContext target : dangerous) {
            evidenceItems.add(snapshotEvidence(target));
        }
        evidenceItems.add("[source: rule_fallback] 触发原因：" + cause);

        String summary = "规则备用提示：智能建议本次未能生成，以下内容由风险快照与避碰规则给出，未经工具评估，请驾驶员自行判断。"
                + "当前危险目标 " + dangerous.size() + " 个，最高等级 " + effectiveLevel(primary).name() + "。";

        return Optional.of(new AdvisoryOutputParser.ParsedAdvisory(summary, affectedTargets, action, evidenceItems));
    }

    /** §3.1: level >= WARNING, or approaching with TCPA strictly below the threshold. Null level counts as SAFE. */
    private static boolean isDangerous(LlmRiskTargetContext target, int tcpaThresholdSeconds) {
        if (effectiveLevel(target).ordinal() >= RiskLevel.WARNING.ordinal()) {
            return true;
        }
        return target.isApproaching() && target.getTcpaSec() < tcpaThresholdSeconds;
    }

    private static RiskLevel effectiveLevel(LlmRiskTargetContext target) {
        return target.getRiskLevel() != null ? target.getRiskLevel() : RiskLevel.SAFE;
    }

    /** §3.2: reuse EncounterRoleResolver; unknown geometry maps to UNKNOWN. */
    private static OwnShipRole resolveRole(LlmRiskTargetContext target) {
        // 快照里已带风险引擎判定的角色时直接使用（只有它知道追越中谁是追越船）
        if (target.getOwnShipRole() != null) {
            return target.getOwnShipRole();
        }
        if (target.getEncounterType() == null
                || (target.getEncounterType() == EncounterType.CROSSING && target.getRelativeBearingDeg() == null)) {
            return OwnShipRole.UNKNOWN;
        }
        EncounterClassificationResult classification = EncounterClassificationResult.builder()
                .targetId(target.getTargetId())
                .encounterType(target.getEncounterType())
                .relativeBearingDeg(
                        target.getRelativeBearingDeg() != null ? target.getRelativeBearingDeg() : 0.0)
                .build();
        return ROLE_RESOLVER.resolve(classification);
    }

    /** §3.3: action per own-ship role; the description must carry the primary target ID and the mandatory wording. */
    private static RecommendedAction actionFor(OwnShipRole role, LlmRiskTargetContext primary) {
        RiskLevel level = effectiveLevel(primary);
        String id = primary.getTargetId();
        AdvisoryActionType type;
        String description;
        switch (role) {
            case MUTUAL_ACTION -> {
                type = AdvisoryActionType.COURSE_CHANGE;
                description = "与目标 " + id + " 对遇。依据 COLREGS 第14条，两船应各自向右转向，从他船左舷通过。具体幅度由驾驶员判断。";
            }
            case GIVE_WAY -> {
                type = AdvisoryActionType.COURSE_CHANGE;
                description = primary.getEncounterType() == EncounterType.OVERTAKING
                        ? "本船正在追越目标 " + id + "，为让路船。依据 COLREGS 第13条与第16条，"
                                + "应宽裕让清被追越船，直至驶过让清为止。具体操纵由驾驶员判断。"
                        : "目标 " + id + " 在本船右舷交叉相遇，本船为让路船。依据 COLREGS 第15、第16条，"
                                + "应及早采取大幅度行动，宽裕让清，避免横越他船前方。具体操纵由驾驶员判断。";
            }
            case STAND_ON -> {
                type = AdvisoryActionType.MAINTAIN_COURSE;
                description = primary.getEncounterType() == EncounterType.OVERTAKING
                        ? "目标 " + id + " 正在追越本船。依据 COLREGS 第13条与第17条，追越船应给被追越船让路，"
                                + "本船保向保速并密切注意其动态。"
                        : "目标 " + id + " 在本船左舷交叉相遇，本船为直航船。依据 COLREGS 第17条，保向保速，"
                                + "密切注意他船行动；他船未采取适当行动时，本船可独自采取操纵行动。";
            }
            default -> {
                type = AdvisoryActionType.MONITOR;
                description = "目标 " + id + " 会遇态势无法判定。依据 COLREGS 第5条、第6条与第7条，"
                        + "加强瞭望，以安全航速行驶，持续判断碰撞危险。";
            }
        }
        if (type == AdvisoryActionType.MAINTAIN_COURSE && level == RiskLevel.ALARM) {
            description = description + "如碰撞已不能单凭他船行动避免，依据第17条(b)款采取最有助于避碰的行动。";
        }
        return RecommendedAction.builder()
                .type(type)
                .description(description)
                .urgency(urgencyFor(level))
                .build();
    }

    /** §3.3: ALARM -> IMMEDIATE, WARNING -> HIGH, others -> MEDIUM. */
    private static AdvisoryUrgency urgencyFor(RiskLevel level) {
        return switch (level) {
            case ALARM -> AdvisoryUrgency.IMMEDIATE;
            case WARNING -> AdvisoryUrgency.HIGH;
            default -> AdvisoryUrgency.MEDIUM;
        };
    }

    /** §3.4: one evidence line per dangerous target, numbers formatted with Locale.ROOT. */
    private static String snapshotEvidence(LlmRiskTargetContext target) {
        String encounterType = target.getEncounterType() != null ? target.getEncounterType().name() : "未知";
        String bearing = target.getRelativeBearingDeg() != null
                ? String.format(Locale.ROOT, "，相对方位 %.0f°", target.getRelativeBearingDeg())
                : "";
        return String.format(Locale.ROOT,
                "[source: risk_snapshot] 目标 %s：风险等级 %s，DCPA %.2f nm，TCPA %.0f s，会遇类型 %s%s",
                target.getTargetId(),
                effectiveLevel(target).name(),
                target.getDcpaNm(),
                target.getTcpaSec(),
                encounterType,
                bearing);
    }
}
