package com.whut.map.map_service.llm.agent.advisory;

import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.graph.InlandSituation;
import com.whut.map.map_service.llm.agent.graph.waterway.InlandAssessment;
import com.whut.map.map_service.llm.agent.graph.waterway.InlandEncounterResolver;
import com.whut.map.map_service.llm.agent.graph.waterway.NavigationMode;
import com.whut.map.map_service.llm.agent.graph.waterway.NavigationModeThresholds;
import com.whut.map.map_service.llm.agent.graph.waterway.WaterwayReachTable;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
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
 * 本船位于内河河段表内时，改用《内河避碰规则》按上行、下行、横越判定的让路关系与条文。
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
        return build(snapshot, tcpaThresholdSeconds, cause, null, NavigationModeThresholds.DEFAULT);
    }

    /**
     * @param reachTable 分河段下行方位表；为 null 或本船不在表内时按 COLREGS 生成
     */
    public static Optional<AdvisoryOutputParser.ParsedAdvisory> build(
            AgentSnapshot snapshot, int tcpaThresholdSeconds, String cause,
            WaterwayReachTable reachTable, NavigationModeThresholds thresholds) {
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

        Optional<InlandAssessment> inland = assessInland(snapshot, primary, reachTable,
                thresholds != null ? thresholds : NavigationModeThresholds.DEFAULT);
        RecommendedAction action = inland.isPresent()
                ? inlandActionFor(inland.get(), primary)
                : actionFor(resolveRole(primary), primary);
        List<String> evidenceItems = new ArrayList<>();
        for (LlmRiskTargetContext target : dangerous) {
            evidenceItems.add(snapshotEvidence(target));
        }
        inland.ifPresent(assessment -> evidenceItems.add(waterwayEvidence(assessment, primary)));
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

    /** 本船与主要目标都有位置、且本船位于内河河段表内时，按《内河避碰规则》判定态势。 */
    private static Optional<InlandAssessment> assessInland(AgentSnapshot snapshot, LlmRiskTargetContext primary,
                                                           WaterwayReachTable reachTable,
                                                           NavigationModeThresholds thresholds) {
        if (reachTable == null || reachTable.isEmpty()) {
            return Optional.empty();
        }
        LlmRiskOwnShipContext own = snapshot.riskContext().getOwnShip();
        if (own == null || !hasPosition(own.getLatitude(), own.getLongitude())
                || !hasPosition(primary.getLatitude(), primary.getLongitude())) {
            return Optional.empty();
        }
        boolean ownShipOvertaking = primary.getEncounterType() == EncounterType.OVERTAKING
                && primary.getOwnShipRole() == OwnShipRole.GIVE_WAY;
        return InlandEncounterResolver.assess(reachTable, thresholds,
                own.getLatitude(), own.getLongitude(), own.getCog(),
                primary.getLatitude(), primary.getLongitude(), primary.getCourseDeg(),
                primary.getEncounterType(), ownShipOvertaking);
    }

    private static boolean hasPosition(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon) && !(lat == 0.0 && lon == 0.0);
    }

    /**
     * 内河版本的动作与文字，条文引用《内河避碰规则》，不出现 COLREGS。
     * 内河规则对被让路船没有“保向保速”的义务（第九条要求注意让路船行动并协助避让），
     * 因此被让路船的动作类型用 MONITOR（前端显示“持续监控”），不用 MAINTAIN_COURSE（“保持航向”）。
     */
    private static RecommendedAction inlandActionFor(InlandAssessment assessment, LlmRiskTargetContext primary) {
        RiskLevel level = effectiveLevel(primary);
        String id = primary.getTargetId();
        OwnShipRole role = assessment.ownShipRole();
        AdvisoryActionType type;
        String description;
        switch (assessment.situation()) {
            case HEAD_ON_ALONG_FAIRWAY -> {
                if (role == OwnShipRole.GIVE_WAY) {
                    type = AdvisoryActionType.COURSE_CHANGE;
                    description = "本船上行，与下行目标 " + id + " 对驶相遇，本船为让路船。依据《内河避碰规则》第十条，"
                            + "上行船应当避让下行船；会船舷侧按下行船的会船声号执行，并立即回答相应声号（第四十四条）。"
                            + "具体操纵由驾驶员判断。";
                } else {
                    type = AdvisoryActionType.MONITOR;
                    description = "本船下行，与上行目标 " + id + " 对驶相遇，上行船应当避让本船（《内河避碰规则》第十条）。"
                            + "本船应在相距 1 千米以上时及早鸣放会船声号表明会船舷侧（第四十四条），"
                            + "并注意他船行动，按当时情况协助避让（第九条）。";
                }
            }
            case OVERTAKING -> {
                if (role == OwnShipRole.GIVE_WAY) {
                    type = AdvisoryActionType.COURSE_CHANGE;
                    description = "本船正在追越目标 " + id + "，为让路船。依据《内河避碰规则》第十一条，"
                            + "追越前应鸣放追越声号并取得被追越船同意，追越中不得过于逼近、禁止拦阻其船头；"
                            + "狭窄、弯曲航段及桥梁水域禁止追越。具体操纵由驾驶员判断。";
                } else {
                    type = AdvisoryActionType.MONITOR;
                    description = "目标 " + id + " 正在追越本船，追越船应当避让本船（《内河避碰规则》第十一条）。"
                            + "听到追越声号后条件许可时应当同意，并尽可能让出部分航道或减速；注意其动态，协助避让（第九条）。";
                }
            }
            case CROSSING_RIVER_VS_ALONG_FAIRWAY -> {
                if (role == OwnShipRole.GIVE_WAY) {
                    type = AdvisoryActionType.COURSE_CHANGE;
                    description = "本船正在横越，目标 " + id + " 顺航道行驶。依据《内河避碰规则》第十二条，"
                            + "横越船应当避让顺航道行驶的船，不得在其前方突然、强行横越。具体操纵由驾驶员判断。";
                } else {
                    type = AdvisoryActionType.MONITOR;
                    description = "目标 " + id + " 正在横越，本船顺航道行驶，横越船应当避让本船（《内河避碰规则》第十二条）。"
                            + "注意其动态，按当时情况协助避让（第九条）。";
                }
            }
            case CROSSING_RIVER_SAME_FLOW, CROSSING_RIVER_OPPOSITE_FLOW -> {
                boolean sameFlow = assessment.situation() == InlandSituation.CROSSING_RIVER_SAME_FLOW;
                String basis = sameFlow ? "两横越船同流向，有他船在本船右舷者让路" : "两横越船不同流向，上行方向的船让路";
                if (role == OwnShipRole.GIVE_WAY) {
                    type = AdvisoryActionType.COURSE_CHANGE;
                    description = "本船与目标 " + id + " 均在横越，本船为让路船。依据《内河避碰规则》第十二条，"
                            + basis + "。应及早让清他船，不得在其前方强行横越。具体操纵由驾驶员判断。";
                } else {
                    type = AdvisoryActionType.MONITOR;
                    description = "本船与目标 " + id + " 均在横越，目标为让路船。依据《内河避碰规则》第十二条，"
                            + basis + "。注意其动态，按当时情况协助避让（第九条）。";
                }
            }
            case SAME_DIRECTION_ALONG_FAIRWAY -> {
                type = AdvisoryActionType.MONITOR;
                description = "本船与目标 " + id + " 同向顺航道行驶，未构成追越，规则未规定让路关系。"
                        + "依据《内河避碰规则》第十三条，尾随时应当与前船保持适当距离；加强了望，持续判断碰撞危险。";
            }
            default -> {
                type = AdvisoryActionType.MONITOR;
                description = "目标 " + id + " 与本船位于内河河段，但上行、下行或横越无法判定，内河让路关系不能确定。"
                        + "加强了望，以安全航速行驶，持续判断碰撞危险。";
            }
        }
        if (level == RiskLevel.ALARM && type != AdvisoryActionType.COURSE_CHANGE) {
            description = description + "如两船已逼近或处于紧迫局面，依据第三条采取最有助于避碰的行动，必要时可以背离规则。";
        }
        return RecommendedAction.builder()
                .type(type)
                .description(description)
                .urgency(urgencyFor(level))
                .build();
    }

    private static String waterwayEvidence(InlandAssessment assessment, LlmRiskTargetContext primary) {
        return String.format(Locale.ROOT,
                "[source: waterway] 河段 %s（下行方位 %.0f°%s）：本船%s，目标 %s %s，按《内河避碰规则》判定为%s；航行方式判定阈值为暂定值",
                assessment.reach().reachId(),
                assessment.reach().downstreamBearingDeg(),
                assessment.reach().bend() ? "，弯道段" : "",
                modeZh(assessment.ownMode()),
                primary.getTargetId(),
                modeZh(assessment.targetMode()),
                situationZh(assessment.situation()));
    }

    private static String modeZh(NavigationMode mode) {
        return switch (mode) {
            case DOWNBOUND -> "下行";
            case UPBOUND -> "上行";
            case CROSSING_RIVER -> "横越";
            case UNDETERMINED -> "航行方式待定";
        };
    }

    private static String situationZh(InlandSituation situation) {
        return switch (situation) {
            case HEAD_ON_ALONG_FAIRWAY -> "对驶相遇";
            case OVERTAKING -> "追越";
            case CROSSING_RIVER_VS_ALONG_FAIRWAY -> "横越船与顺航道船相遇";
            case CROSSING_RIVER_SAME_FLOW -> "同流向两横越船相遇";
            case CROSSING_RIVER_OPPOSITE_FLOW -> "不同流向两横越船相遇";
            case SAME_DIRECTION_ALONG_FAIRWAY -> "同向顺航道行驶";
            case UNDETERMINED -> "态势待定";
        };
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
