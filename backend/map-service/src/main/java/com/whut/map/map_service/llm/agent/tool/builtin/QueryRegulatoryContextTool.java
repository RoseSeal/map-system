package com.whut.map.map_service.llm.agent.tool.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.whut.map.map_service.llm.agent.AgentSnapshot;
import com.whut.map.map_service.llm.agent.ToolCall;
import com.whut.map.map_service.llm.agent.ToolDefinition;
import com.whut.map.map_service.llm.agent.ToolResult;
import com.whut.map.map_service.llm.agent.graph.GraphQueryPort;
import com.whut.map.map_service.llm.agent.graph.InlandSituation;
import com.whut.map.map_service.llm.agent.graph.ManeuverAction;
import com.whut.map.map_service.llm.agent.graph.RegulatoryContext;
import com.whut.map.map_service.llm.agent.graph.RegulatoryQuery;
import com.whut.map.map_service.llm.agent.graph.Rule;
import com.whut.map.map_service.llm.agent.graph.RuleRegime;
import com.whut.map.map_service.llm.agent.graph.VisibilityCondition;
import com.whut.map.map_service.llm.agent.graph.waterway.InlandAssessment;
import com.whut.map.map_service.llm.agent.graph.waterway.InlandEncounterResolver;
import com.whut.map.map_service.llm.agent.graph.waterway.NavigationModeThresholds;
import com.whut.map.map_service.llm.agent.graph.waterway.WaterwayReachTable;
import com.whut.map.map_service.llm.agent.tool.AgentTool;
import com.whut.map.map_service.llm.agent.tool.AgentToolNames;
import com.whut.map.map_service.llm.dto.LlmRiskOwnShipContext;
import com.whut.map.map_service.llm.dto.LlmRiskTargetContext;
import com.whut.map.map_service.risk.engine.encounter.EncounterClassificationResult;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import com.whut.map.map_service.shared.domain.ShipStatus;
import com.whut.map.map_service.tracking.store.TargetDerivedSnapshot;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "llm.graph", name = "enabled", havingValue = "true")
public class QueryRegulatoryContextTool implements AgentTool {

    private final ObjectMapper mapper;
    private final GraphQueryPort graphQueryPort;
    private final WaterwayReachTable reachTable;
    private final NavigationModeThresholds thresholds;
    private final ToolDefinition definition;

    public QueryRegulatoryContextTool(ObjectMapper mapper, GraphQueryPort graphQueryPort,
                                      WaterwayReachTable reachTable, NavigationModeThresholds thresholds) {
        this.mapper = mapper;
        this.graphQueryPort = graphQueryPort;
        this.reachTable = reachTable != null ? reachTable : WaterwayReachTable.empty();
        this.thresholds = thresholds != null ? thresholds : NavigationModeThresholds.DEFAULT;

        ObjectNode schema = mapper.createObjectNode().put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        properties.putObject("target_id")
                .put("type", "string")
                .put("description", "Optional. Target ship ID to derive encounter_type and own_ship_role from snapshot.");
        properties.putObject("encounter_type")
                .put("type", "string")
                .put("description", "Optional. Overrides snapshot-derived encounter type. Enum: HEAD_ON, OVERTAKING, CROSSING, UNDEFINED.");
        properties.putObject("own_ship_role")
                .put("type", "string")
                .put("description", "Optional. Overrides snapshot-derived own-ship role. Enum: GIVE_WAY, STAND_ON, MUTUAL_ACTION, UNKNOWN, NOT_APPLICABLE.");
        properties.putObject("inland_situation")
                .put("type", "string")
                .put("description", "Optional, inland waters only. Overrides the derived inland situation. Enum: HEAD_ON_ALONG_FAIRWAY, OVERTAKING, CROSSING_RIVER_VS_ALONG_FAIRWAY, CROSSING_RIVER_SAME_FLOW, CROSSING_RIVER_OPPOSITE_FLOW, SAME_DIRECTION_ALONG_FAIRWAY, UNDETERMINED.");
        properties.putObject("visibility_condition")
                .put("type", "string")
                .put("description", "Optional. Default OPEN_VISIBILITY. Enum: OPEN_VISIBILITY, RESTRICTED_VISIBILITY, UNKNOWN.");
        schema.putArray("required");

        this.definition = new ToolDefinition(
                AgentToolNames.QUERY_REGULATORY_CONTEXT,
                "Query the regulatory context for the current encounter. When own ship is inside a river reach of the inland waterway table, "
                        + "returns China Inland Collision Avoidance Rules (regime CN_INLAND, roles decided by up-bound / down-bound / crossing); "
                        + "otherwise COLREGS Part B (regime COLREGS). Returns applicable rules, recommended maneuver actions, and limitations. "
                        + "Read encounter_type / own_ship_role from the snapshot if not provided.",
                schema
        );
    }

    @Override
    public ToolDefinition getDefinition() {
        return definition;
    }

    @Override
    public ToolResult execute(ToolCall call, AgentSnapshot snapshot) {
        String targetId = stringArg(call, "target_id");
        String explicitEncounterType = stringArg(call, "encounter_type");
        String explicitOwnShipRole = stringArg(call, "own_ship_role");
        String visibilityStr = stringArg(call, "visibility_condition");
        String explicitInlandSituation = stringArg(call, "inland_situation");

        EncounterType encounterType = null;
        OwnShipRole ownShipRole = null;
        boolean ownShipOvertaking = false;
        List<String> assumptions = new ArrayList<>();

        if (targetId != null) {
            TargetDerivedSnapshot derived = snapshot.targetDetails() != null
                    ? snapshot.targetDetails().get(targetId) : null;
            if (derived == null) {
                return errorResult(call, "TARGET_NOT_FOUND",
                        "Target " + targetId + " not found in snapshot_version " + snapshot.snapshotVersion());
            }
            EncounterClassificationResult enc = derived.encounterResult();
            if (enc != null) {
                encounterType = enc.getEncounterType();
                ownShipRole = enc.getOwnShipRole();
                ownShipOvertaking = enc.isOwnShipOvertaking();
            }
        }

        if (explicitEncounterType != null) {
            EncounterType parsed = parseEnum(EncounterType.class, explicitEncounterType);
            if (parsed == null) {
                return errorResult(call, "INVALID_ARGUMENT",
                        "Unknown encounter_type '" + explicitEncounterType + "'");
            }
            encounterType = parsed;
            assumptions.add("override:encounter_type");
        }

        if (explicitOwnShipRole != null) {
            OwnShipRole parsed = parseEnum(OwnShipRole.class, explicitOwnShipRole);
            if (parsed == null) {
                return errorResult(call, "INVALID_ARGUMENT",
                        "Unknown own_ship_role '" + explicitOwnShipRole + "'");
            }
            ownShipRole = parsed;
            assumptions.add("override:own_ship_role");
        }

        // 本船位于内河河段表内时改用《内河避碰规则》，让路关系按上行、下行、横越重新判定
        Optional<double[]> ownPos = ownShipPosition(snapshot);
        boolean inland = ownPos.isPresent() && reachTable.locate(ownPos.get()[0], ownPos.get()[1]).isPresent();

        if (encounterType == null && ownShipRole == null && !(inland && targetId != null)) {
            return errorResult(call, "INVALID_ARGUMENT",
                    "either target_id or (encounter_type, own_ship_role) must be provided");
        }

        InlandSituation inlandOverride = null;
        if (explicitInlandSituation != null) {
            inlandOverride = parseEnum(InlandSituation.class, explicitInlandSituation);
            if (inlandOverride == null) {
                return errorResult(call, "INVALID_ARGUMENT",
                        "Unknown inland_situation '" + explicitInlandSituation + "'");
            }
        }

        VisibilityCondition visibility = VisibilityCondition.OPEN_VISIBILITY;
        if (visibilityStr != null) {
            VisibilityCondition parsed = parseEnum(VisibilityCondition.class, visibilityStr);
            if (parsed != null) {
                visibility = parsed;
            }
        }

        if (encounterType == EncounterType.OVERTAKING) {
            assumptions.add("overtaking_role_inferred_from_geometry_only_converging_speed_not_verified");
        }

        if (inland) {
            return executeInland(call, snapshot, targetId, ownPos.get(), encounterType, ownShipOvertaking,
                    explicitOwnShipRole != null ? ownShipRole : null, inlandOverride, visibility, assumptions);
        }

        RegulatoryContext context = graphQueryPort.findRegulatoryContext(
                new RegulatoryQuery(encounterType, ownShipRole, null, visibility));

        ObjectNode payload = mapper.createObjectNode()
                .put("status", "OK")
                .put("snapshot_version", snapshot.snapshotVersion())
                .put("regime", RuleRegime.COLREGS.name());
        if (encounterType != null) payload.put("encounter_type", encounterType.name());
        else payload.putNull("encounter_type");
        if (ownShipRole != null) payload.put("own_ship_role", ownShipRole.name());
        else payload.putNull("own_ship_role");
        payload.put("visibility_condition", visibility.name());

        buildRulesArray(payload, context.rules());
        buildActionsArray(payload, context.recommendedActions());
        buildStringArray(payload, "limitations", context.limitations());
        buildStringArray(payload, "assumptions", assumptions);

        return new ToolResult(call.callId(), call.toolName(), payload);
    }

    private ToolResult executeInland(ToolCall call, AgentSnapshot snapshot, String targetId, double[] ownPos,
                                     EncounterType encounterType, boolean ownShipOvertaking,
                                     OwnShipRole roleOverride, InlandSituation situationOverride,
                                     VisibilityCondition visibility, List<String> assumptions) {
        InlandSituation situation = null;
        OwnShipRole ownShipRole = null;
        InlandAssessment assessment = null;
        List<String> limitations = new ArrayList<>();

        Optional<double[]> targetPos = targetId != null ? targetPosition(snapshot, targetId) : Optional.empty();
        if (targetPos.isPresent()) {
            assessment = InlandEncounterResolver.assess(reachTable, thresholds,
                    ownPos[0], ownPos[1], ownPos[2],
                    targetPos.get()[0], targetPos.get()[1], targetPos.get()[2],
                    encounterType, ownShipOvertaking).orElse(null);
        }
        if (assessment != null) {
            situation = assessment.situation();
            ownShipRole = assessment.ownShipRole();
            limitations.addAll(assessment.limitations());
        } else if (encounterType == EncounterType.OVERTAKING) {
            // 没有目标位置时只能识别追越，其余态势需要两船的航行方式
            situation = InlandSituation.OVERTAKING;
            ownShipRole = ownShipOvertaking ? OwnShipRole.GIVE_WAY : null;
            limitations.add("inland_situation_requires_target_position");
        } else {
            situation = InlandSituation.UNDETERMINED;
            limitations.add("inland_situation_requires_target_position");
        }

        if (situationOverride != null) {
            situation = situationOverride;
            assumptions.add("override:inland_situation");
        }
        if (roleOverride != null) {
            ownShipRole = roleOverride;
        }

        RegulatoryContext context = graphQueryPort.findRegulatoryContext(new RegulatoryQuery(
                encounterType, ownShipRole, null, visibility, RuleRegime.CN_INLAND, situation));
        for (String limitation : context.limitations()) {
            if (!limitations.contains(limitation)) {
                limitations.add(limitation);
            }
        }

        ObjectNode payload = mapper.createObjectNode()
                .put("status", "OK")
                .put("snapshot_version", snapshot.snapshotVersion())
                .put("regime", RuleRegime.CN_INLAND.name());
        if (encounterType != null) payload.put("encounter_type", encounterType.name());
        else payload.putNull("encounter_type");
        if (ownShipRole != null) payload.put("own_ship_role", ownShipRole.name());
        else payload.putNull("own_ship_role");
        payload.put("visibility_condition", visibility.name());

        ObjectNode waterway = payload.putObject("waterway");
        waterway.put("inland_situation", situation.name());
        if (assessment != null) {
            waterway.put("reach_id", assessment.reach().reachId())
                    .put("downstream_bearing_deg", assessment.reach().downstreamBearingDeg())
                    .put("bend", assessment.reach().bend())
                    .put("own_navigation_mode", assessment.ownMode().name())
                    .put("target_navigation_mode", assessment.targetMode().name());
        }

        buildRulesArray(payload, context.rules());
        buildActionsArray(payload, context.recommendedActions());
        buildStringArray(payload, "limitations", limitations);
        buildStringArray(payload, "assumptions", assumptions);

        return new ToolResult(call.callId(), call.toolName(), payload);
    }

    /** 本船位置与对地航向：优先取风险上下文，缺失时取冻结的本船状态。返回 [lat, lon, cog]。 */
    private static Optional<double[]> ownShipPosition(AgentSnapshot snapshot) {
        LlmRiskOwnShipContext own = snapshot.riskContext() != null ? snapshot.riskContext().getOwnShip() : null;
        if (own != null && hasPosition(own.getLatitude(), own.getLongitude())) {
            return Optional.of(new double[]{own.getLatitude(), own.getLongitude(), own.getCog()});
        }
        ShipStatus frozen = snapshot.frozenOwnShip();
        if (frozen != null && hasPosition(frozen.getLatitude(), frozen.getLongitude())) {
            return Optional.of(new double[]{frozen.getLatitude(), frozen.getLongitude(), frozen.getCog()});
        }
        return Optional.empty();
    }

    /** 目标位置与对地航向，返回 [lat, lon, cog]。 */
    private static Optional<double[]> targetPosition(AgentSnapshot snapshot, String targetId) {
        if (snapshot.riskContext() != null && snapshot.riskContext().getTargets() != null) {
            for (LlmRiskTargetContext target : snapshot.riskContext().getTargets()) {
                if (targetId.equals(target.getTargetId()) && hasPosition(target.getLatitude(), target.getLongitude())) {
                    return Optional.of(new double[]{target.getLatitude(), target.getLongitude(), target.getCourseDeg()});
                }
            }
        }
        ShipStatus frozen = snapshot.frozenTargetShips() != null ? snapshot.frozenTargetShips().get(targetId) : null;
        if (frozen != null && hasPosition(frozen.getLatitude(), frozen.getLongitude())) {
            return Optional.of(new double[]{frozen.getLatitude(), frozen.getLongitude(), frozen.getCog()});
        }
        return Optional.empty();
    }

    // 未赋值的 double 经纬度为 0，视为缺失
    private static boolean hasPosition(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon) && !(lat == 0.0 && lon == 0.0);
    }

    private void buildRulesArray(ObjectNode payload, List<Rule> rules) {
        ArrayNode arr = payload.putArray("rules");
        for (Rule rule : rules) {
            ObjectNode node = arr.addObject()
                    .put("rule_id", rule.ruleId())
                    .put("rule_number", rule.ruleNumber())
                    .put("title", rule.title())
                    .put("source_citation", rule.sourceCitation());
            if (rule.summaryEn() != null) node.put("summary_en", rule.summaryEn());
            if (rule.summaryZh() != null) node.put("summary_zh", rule.summaryZh());
            if (rule.principle() != null) node.put("principle", rule.principle());
            ArrayNode lim = node.putArray("limitations");
            if (rule.limitations() != null) rule.limitations().forEach(lim::add);
        }
    }

    private void buildActionsArray(ObjectNode payload, List<ManeuverAction> actions) {
        ArrayNode arr = payload.putArray("recommended_actions");
        for (ManeuverAction action : actions) {
            ObjectNode node = arr.addObject()
                    .put("action_id", action.actionId())
                    .put("type", action.type().name())
                    .put("description_en", action.descriptionEn())
                    .put("description_zh", action.descriptionZh());
            if (action.rationale() != null) node.put("rationale", action.rationale());
        }
    }

    private void buildStringArray(ObjectNode payload, String field, List<String> items) {
        ArrayNode arr = payload.putArray(field);
        if (items != null) items.forEach(arr::add);
    }

    private String stringArg(ToolCall call, String key) {
        if (!call.arguments().has(key) || call.arguments().get(key).isNull()) return null;
        String val = call.arguments().get(key).asText(null);
        return (val == null || val.isBlank()) ? null : val;
    }

    private <E extends Enum<E>> E parseEnum(Class<E> enumClass, String value) {
        try {
            return Enum.valueOf(enumClass, value.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private ToolResult errorResult(ToolCall call, String errorCode, String message) {
        ObjectNode payload = mapper.createObjectNode()
                .put("status", "ERROR")
                .put("error_code", errorCode)
                .put("message", message);
        return new ToolResult(call.callId(), call.toolName(), payload);
    }
}
