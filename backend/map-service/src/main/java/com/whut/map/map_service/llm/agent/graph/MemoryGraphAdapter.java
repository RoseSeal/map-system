package com.whut.map.map_service.llm.agent.graph;

import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MemoryGraphAdapter implements GraphQueryPort {

    private static final String INSUFFICIENT = "insufficient_classification_input";
    private static final String VISIBILITY_NOT_INTEGRATED = "visibility_condition_not_integrated_with_weather_context";
    /** 内河查询时固定附带：2025 年长江航行规则的条目需航道多边形，未参与匹配。 */
    static final String YANGTZE_2025_NOT_EVALUATED = "cn_yangtze_2025_rules_require_channel_polygons_not_evaluated";

    private final List<Rule> rules;
    private final Map<String, ManeuverAction> actionIndex;

    public MemoryGraphAdapter(List<Rule> rules, Map<String, ManeuverAction> actionIndex) {
        this.rules = rules;
        this.actionIndex = actionIndex;
    }

    @Override
    public RegulatoryContext findRegulatoryContext(RegulatoryQuery query) {
        RuleRegime regime = query.regime() != null ? query.regime() : RuleRegime.COLREGS;
        if (regime != RuleRegime.COLREGS) {
            return findInlandContext(query, regime);
        }

        EncounterType encounterType = query.encounterType();
        OwnShipRole ownShipRole = query.ownShipRole();

        if (encounterType == null || encounterType == EncounterType.UNDEFINED
                || ownShipRole == null || ownShipRole == OwnShipRole.UNKNOWN) {
            return insufficient(List.of(INSUFFICIENT));
        }

        boolean openVisibility = isOpenVisibility(query);

        List<Rule> matched = new ArrayList<>();
        for (Rule rule : rules) {
            if (rule.regime() != RuleRegime.COLREGS) {
                continue;
            }
            if (rule.applicableSituations().isEmpty() || rule.applicableRoles().isEmpty()) {
                continue;
            }
            if (openVisibility && hasVisibilityLimitation(rule)) {
                continue;
            }
            if (rule.applicableSituations().contains(encounterType)
                    && rule.applicableRoles().contains(ownShipRole)) {
                matched.add(rule);
            }
        }
        return assemble(matched, ownShipRole, List.of());
    }

    /**
     * 内河体系：按内河会遇态势与本船角色匹配。态势待定或角色未知时返回 insufficient_classification_input。
     * 角色为 NOT_APPLICABLE（规则未规定让路关系，如同向尾随）时只匹配声明了该角色的条目。
     */
    private RegulatoryContext findInlandContext(RegulatoryQuery query, RuleRegime regime) {
        InlandSituation situation = query.inlandSituation();
        OwnShipRole ownShipRole = query.ownShipRole();
        if (situation == null || situation == InlandSituation.UNDETERMINED
                || ownShipRole == null || ownShipRole == OwnShipRole.UNKNOWN) {
            return insufficient(List.of(INSUFFICIENT, YANGTZE_2025_NOT_EVALUATED));
        }

        boolean openVisibility = isOpenVisibility(query);

        List<Rule> matched = new ArrayList<>();
        for (Rule rule : rules) {
            if (rule.regime() != regime) {
                continue;
            }
            List<InlandSituation> situations = rule.applicableInlandSituations();
            if (situations == null || situations.isEmpty() || rule.applicableRoles().isEmpty()) {
                continue;
            }
            if (openVisibility && hasVisibilityLimitation(rule)) {
                continue;
            }
            if (situations.contains(situation) && rule.applicableRoles().contains(ownShipRole)) {
                matched.add(rule);
            }
        }
        return assemble(matched, ownShipRole, List.of(YANGTZE_2025_NOT_EVALUATED));
    }

    private RegulatoryContext assemble(List<Rule> matched, OwnShipRole ownShipRole, List<String> extraLimitations) {
        matched.sort(Comparator.comparingInt((Rule r) -> Integer.parseInt(r.ruleNumber()))
                .thenComparingInt(r -> r.principle() == null ? 0 : r.principle().length()));

        Set<String> actionIdsSeen = new LinkedHashSet<>();
        Set<String> limitationsSeen = new LinkedHashSet<>();
        for (Rule rule : matched) {
            List<String> actionIds = rule.recommendedActionIdsFor(ownShipRole);
            if (actionIds != null) {
                actionIdsSeen.addAll(actionIds);
            }
            if (rule.limitations() != null) {
                limitationsSeen.addAll(rule.limitations());
            }
        }
        limitationsSeen.addAll(extraLimitations);

        List<ManeuverAction> actions = new ArrayList<>();
        for (String id : actionIdsSeen) {
            ManeuverAction action = actionIndex.get(id);
            if (action != null) {
                actions.add(action);
            }
        }

        return new RegulatoryContext(
                Collections.unmodifiableList(matched),
                Collections.unmodifiableList(actions),
                Collections.unmodifiableList(new ArrayList<>(limitationsSeen))
        );
    }

    private static RegulatoryContext insufficient(List<String> limitations) {
        return new RegulatoryContext(Collections.emptyList(), Collections.emptyList(), limitations);
    }

    private static boolean isOpenVisibility(RegulatoryQuery query) {
        return query.visibilityCondition() == null
                || query.visibilityCondition() == VisibilityCondition.OPEN_VISIBILITY;
    }

    private static boolean hasVisibilityLimitation(Rule rule) {
        return rule.limitations() != null && rule.limitations().contains(VISIBILITY_NOT_INTEGRATED);
    }
}
