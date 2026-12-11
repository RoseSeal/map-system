package com.whut.map.map_service.llm.agent.graph;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.whut.map.map_service.llm.config.LlmProperties;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class MemoryGraphLoader {

    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;
    private final LlmProperties llmProperties;

    @Bean
    @ConditionalOnProperty(prefix = "llm.graph", name = "enabled", havingValue = "true")
    public GraphQueryPort graphQueryPort() {
        Map<String, ManeuverAction> actionIndex = new LinkedHashMap<>();
        List<Rule> rules = new ArrayList<>();
        loadSource(llmProperties.getGraph().getResourcePath(), RuleRegime.COLREGS, actionIndex, rules);
        String inlandPath = llmProperties.getGraph().getInlandResourcePath();
        if (inlandPath != null && !inlandPath.isBlank()) {
            loadSource(inlandPath, RuleRegime.CN_INLAND, actionIndex, rules);
        }
        return new MemoryGraphAdapter(List.copyOf(rules), actionIndex);
    }

    /**
     * 读取一个规则文件，动作并入共享索引（actionId 全局唯一），规则追加到 rules。
     * 文件顶层可写 "regime"，规则也可单独写 "regime"；都不写时用 defaultRegime。
     * 同一体系内 ruleNumber 不得重复，ruleId 全局不得重复。
     */
    private void loadSource(String resourcePath, RuleRegime defaultRegime,
                            Map<String, ManeuverAction> actionIndex, List<Rule> rules) {
        String source = sourceLabel(resourcePath);
        try (InputStream in = resourceLoader.getResource(resourcePath).getInputStream()) {
            JsonNode root = objectMapper.readTree(in);
            RuleRegime fileRegime = root.hasNonNull("regime")
                    ? parseEnum(RuleRegime.class, root.get("regime").asText(), source)
                    : defaultRegime;
            int actionsBefore = actionIndex.size();
            int rulesBefore = rules.size();
            loadActions(root, source, actionIndex);
            loadRules(root, source, fileRegime, actionIndex, rules);
            log.info("Regulatory graph loaded: {} rules, {} actions from {}",
                    rules.size() - rulesBefore, actionIndex.size() - actionsBefore, resourcePath);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load regulatory graph from " + resourcePath, e);
        }
    }

    private static String sourceLabel(String resourcePath) {
        String label = resourcePath;
        int colon = label.indexOf(':');
        if (colon >= 0) {
            label = label.substring(colon + 1);
        }
        while (label.startsWith("/")) {
            label = label.substring(1);
        }
        return label;
    }

    private void loadActions(JsonNode root, String source, Map<String, ManeuverAction> index) {
        JsonNode actionsNode = root.get("maneuverActions");
        if (actionsNode == null || !actionsNode.isArray()) {
            throw new IllegalStateException(source + ": missing or invalid 'maneuverActions' array");
        }

        for (JsonNode node : actionsNode) {
            String actionId = requiredText(node, "actionId", "maneuverAction", source);
            if (index.containsKey(actionId)) {
                throw new IllegalStateException(source + ": duplicate actionId '" + actionId + "'");
            }
            String context = "maneuverAction[" + actionId + "]";
            ManeuverActionType type = parseEnum(ManeuverActionType.class,
                    requiredText(node, "type", context, source), source);
            ManeuverAction action = new ManeuverAction(
                    actionId,
                    type,
                    requiredText(node, "descriptionEn", context, source),
                    requiredText(node, "descriptionZh", context, source),
                    textOrNull(node, "rationale")
            );
            index.put(actionId, action);
        }
    }

    private void loadRules(JsonNode root, String source, RuleRegime fileRegime,
                           Map<String, ManeuverAction> actionIndex, List<Rule> rules) {
        JsonNode rulesNode = root.get("rules");
        if (rulesNode == null || !rulesNode.isArray()) {
            throw new IllegalStateException(source + ": missing or invalid 'rules' array");
        }

        Set<String> seenRuleIds = new HashSet<>();
        Set<String> seenRuleNumbers = new HashSet<>();
        for (Rule existing : rules) {
            seenRuleIds.add(existing.ruleId());
            seenRuleNumbers.add(existing.regime() + "#" + existing.ruleNumber());
        }

        for (JsonNode node : rulesNode) {
            String ruleId = requiredText(node, "ruleId", "rule", source);
            if (!seenRuleIds.add(ruleId)) {
                throw new IllegalStateException(source + ": duplicate ruleId '" + ruleId + "'");
            }
            String context = "rule[" + ruleId + "]";
            RuleRegime regime = node.hasNonNull("regime")
                    ? parseEnum(RuleRegime.class, node.get("regime").asText(), source)
                    : fileRegime;
            String ruleNumber = requiredText(node, "ruleNumber", context, source);
            try {
                Integer.parseInt(ruleNumber);
            } catch (NumberFormatException e) {
                throw new IllegalStateException(source + ": rule '" + ruleId + "' has non-numeric ruleNumber '" + ruleNumber + "'");
            }
            if (!seenRuleNumbers.add(regime + "#" + ruleNumber)) {
                throw new IllegalStateException(source + ": duplicate ruleNumber '" + ruleNumber + "' in regime " + regime);
            }

            List<EncounterType> situations = parseEnumList(
                    EncounterType.class, node.get("applicableSituations"), ruleId, "encounterType", source);
            List<InlandSituation> inlandSituations = parseEnumList(
                    InlandSituation.class, node.get("applicableInlandSituations"), ruleId, "inlandSituation", source);
            List<OwnShipRole> roles = parseEnumList(
                    OwnShipRole.class, node.get("applicableRoles"), ruleId, "ownShipRole", source);
            List<String> recommendedActionIds = parseStringList(node.get("recommendedActionIds"));
            Map<OwnShipRole, List<String>> actionIdsByRole =
                    parseActionIdsByRole(node.get("recommendedActionIdsByRole"), ruleId, source);
            List<String> limitations = parseStringList(node.get("limitations"));

            List<String> referenced = new ArrayList<>(recommendedActionIds);
            actionIdsByRole.values().forEach(referenced::addAll);
            for (String actionId : referenced) {
                if (!actionIndex.containsKey(actionId)) {
                    throw new IllegalStateException(
                            source + ": rule '" + ruleId + "' references unknown actionId '" + actionId + "'");
                }
            }

            rules.add(new Rule(
                    ruleId,
                    ruleNumber,
                    requiredText(node, "title", context, source),
                    textOrNull(node, "part"),
                    textOrNull(node, "section"),
                    requiredText(node, "summaryEn", context, source),
                    textOrNull(node, "summaryZh"),
                    textOrNull(node, "principle"),
                    requiredText(node, "sourceCitation", context, source),
                    situations,
                    roles,
                    recommendedActionIds,
                    limitations,
                    textOrNull(node, "fullText"),
                    regime,
                    inlandSituations,
                    actionIdsByRole
            ));
        }
    }

    private Map<OwnShipRole, List<String>> parseActionIdsByRole(JsonNode node, String ruleId, String source) {
        Map<OwnShipRole, List<String>> result = new EnumMap<>(OwnShipRole.class);
        if (node == null || node.isNull()) return result;
        if (!node.isObject()) {
            throw new IllegalStateException(
                    source + ": rule '" + ruleId + "' has invalid 'recommendedActionIdsByRole' (object expected)");
        }
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            OwnShipRole role;
            try {
                role = OwnShipRole.valueOf(entry.getKey());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                        source + ": rule '" + ruleId + "' has unknown ownShipRole '" + entry.getKey() + "'");
            }
            result.put(role, parseStringList(entry.getValue()));
        }
        return result;
    }

    private <E extends Enum<E>> List<E> parseEnumList(
            Class<E> enumClass, JsonNode node, String ruleId, String label, String source) {
        List<E> result = new ArrayList<>();
        if (node == null || !node.isArray()) return result;
        for (JsonNode item : node) {
            String val = item.asText(null);
            if (val == null || val.isBlank()) continue;
            try {
                result.add(Enum.valueOf(enumClass, val));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException(
                        source + ": rule '" + ruleId + "' has unknown " + label + " '" + val + "'");
            }
        }
        return result;
    }

    private List<String> parseStringList(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node == null || !node.isArray()) return result;
        for (JsonNode item : node) {
            String val = item.asText(null);
            if (val != null && !val.isBlank()) result.add(val);
        }
        return result;
    }

    private String requiredText(JsonNode node, String field, String context, String source) {
        JsonNode f = node.get(field);
        if (f == null || f.isNull() || f.asText("").isBlank()) {
            throw new IllegalStateException(
                    source + ": missing required field '" + field + "' in " + context);
        }
        return f.asText();
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode f = node.get(field);
        if (f == null || f.isNull()) return null;
        String val = f.asText(null);
        return (val == null || val.isBlank()) ? null : val;
    }

    private <E extends Enum<E>> E parseEnum(Class<E> enumClass, String value, String source) {
        try {
            return Enum.valueOf(enumClass, value);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(source + ": unknown enum value '" + value + "' for " + enumClass.getSimpleName());
        }
    }
}
