package com.whut.map.map_service.llm.agent.graph.waterway;

import com.whut.map.map_service.llm.agent.graph.InlandSituation;
import com.whut.map.map_service.risk.engine.encounter.EncounterType;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;
import com.whut.map.map_service.shared.util.GeoUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 按《内河避碰规则》判定本船对一艘目标的让路关系。只依据位置、对地航向和河段下行方位，
 * 不使用船型、声号、航道多边形等信息，局限在结果的 limitations 中列出。
 *
 * <ul>
 *   <li>追越：沿用风险引擎的几何判定（正横后大于 22.5°），追越船让路（第十一条）</li>
 *   <li>对驶：两船顺航道且方向相反，上行船让下行船（第十条）</li>
 *   <li>横越船与顺航道船：横越船让路（第十二条（一））</li>
 *   <li>两横越船同流向：右舷有他船者让路（第十二条（二））；不同流向：上行方向的船让路（第十二条（三））</li>
 *   <li>同向顺航道、未构成追越：规则未规定让路关系（NOT_APPLICABLE）</li>
 * </ul>
 */
public final class InlandEncounterResolver {

    public static final String THRESHOLDS_PROVISIONAL = "navigation_mode_thresholds_provisional";
    public static final String REACH_IS_BEND = "reach_is_bend_downstream_bearing_less_reliable";
    public static final String REACH_AT_TABLE_EDGE = "reach_at_table_edge";
    public static final String SPECIAL_VESSELS_NOT_EXCLUDED =
            "special_vessel_types_not_excluded_ferry_engineering_deep_draught_fast_craft";
    public static final String CHANNEL_POLYGONS_NOT_AVAILABLE =
            "tributary_branch_bridge_and_traffic_separation_polygons_not_available";
    public static final String MEETING_SIDE_NOT_OBSERVABLE =
            "meeting_side_set_by_downbound_sound_signal_not_observable_in_ais";
    public static final String OVERTAKING_CONSENT_NOT_OBSERVABLE = "overtaking_consent_not_observable_in_ais";
    public static final String OVERTAKING_GEOMETRY_ONLY =
            "overtaking_role_inferred_from_geometry_only_converging_speed_not_verified";
    public static final String FLOW_DIRECTION_INTERPRETED =
            "crossing_flow_direction_taken_as_sign_of_along_river_course_component";
    public static final String NAVIGATION_MODE_UNDETERMINED = "navigation_mode_undetermined";

    /** 横越船沿河分量的符号判定死区（cos 值），对应约 1°。 */
    private static final double FLOW_SIGN_DEADBAND = Math.sin(Math.toRadians(1.0));

    private InlandEncounterResolver() {
    }

    /**
     * @param encounterType     风险引擎的会遇类型（只用于识别追越）
     * @param ownShipOvertaking 风险引擎判定本船是否为追越船（仅 OVERTAKING 时有意义）
     * @return 本船不在河段表内时为空，调用方应继续使用 COLREGS
     */
    public static Optional<InlandAssessment> assess(
            WaterwayReachTable table, NavigationModeThresholds thresholds,
            double ownLat, double ownLon, double ownCog,
            double tgtLat, double tgtLon, double tgtCog,
            EncounterType encounterType, boolean ownShipOvertaking) {
        if (table == null || table.isEmpty()) {
            return Optional.empty();
        }
        Optional<WaterwayReach> ownReachOpt = table.locate(ownLat, ownLon);
        if (ownReachOpt.isEmpty()) {
            return Optional.empty();
        }
        WaterwayReach ownReach = ownReachOpt.get();
        WaterwayReach tgtReach = table.locate(tgtLat, tgtLon).orElse(ownReach);

        NavigationMode ownMode = WaterwayReachTable.navigationMode(ownCog, ownReach.downstreamBearingDeg(), thresholds);
        NavigationMode tgtMode = WaterwayReachTable.navigationMode(tgtCog, tgtReach.downstreamBearingDeg(), thresholds);

        List<String> limitations = new ArrayList<>();
        limitations.add(THRESHOLDS_PROVISIONAL);
        if (ownReach.bend() || tgtReach.bend()) {
            limitations.add(REACH_IS_BEND);
        }
        if (ownReach.edge() || tgtReach.edge()) {
            limitations.add(REACH_AT_TABLE_EDGE);
        }
        limitations.add(SPECIAL_VESSELS_NOT_EXCLUDED);
        limitations.add(CHANNEL_POLYGONS_NOT_AVAILABLE);

        InlandSituation situation;
        OwnShipRole role;

        if (encounterType == EncounterType.OVERTAKING) {
            situation = InlandSituation.OVERTAKING;
            role = ownShipOvertaking ? OwnShipRole.GIVE_WAY : OwnShipRole.STAND_ON;
            limitations.add(OVERTAKING_GEOMETRY_ONLY);
            limitations.add(OVERTAKING_CONSENT_NOT_OBSERVABLE);
        } else if (ownMode == NavigationMode.UNDETERMINED || tgtMode == NavigationMode.UNDETERMINED) {
            situation = InlandSituation.UNDETERMINED;
            role = OwnShipRole.UNKNOWN;
            limitations.add(NAVIGATION_MODE_UNDETERMINED);
        } else if (isAlong(ownMode) && isAlong(tgtMode)) {
            if (ownMode != tgtMode) {
                situation = InlandSituation.HEAD_ON_ALONG_FAIRWAY;
                role = ownMode == NavigationMode.UPBOUND ? OwnShipRole.GIVE_WAY : OwnShipRole.STAND_ON;
                limitations.add(MEETING_SIDE_NOT_OBSERVABLE);
            } else {
                situation = InlandSituation.SAME_DIRECTION_ALONG_FAIRWAY;
                role = OwnShipRole.NOT_APPLICABLE;
            }
        } else if (ownMode == NavigationMode.CROSSING_RIVER && tgtMode == NavigationMode.CROSSING_RIVER) {
            double ownFlow = Math.cos(Math.toRadians(ownCog - ownReach.downstreamBearingDeg()));
            double tgtFlow = Math.cos(Math.toRadians(tgtCog - tgtReach.downstreamBearingDeg()));
            limitations.add(FLOW_DIRECTION_INTERPRETED);
            if (Math.abs(ownFlow) < FLOW_SIGN_DEADBAND || Math.abs(tgtFlow) < FLOW_SIGN_DEADBAND) {
                situation = InlandSituation.UNDETERMINED;
                role = OwnShipRole.UNKNOWN;
                limitations.add(NAVIGATION_MODE_UNDETERMINED);
            } else if (Math.signum(ownFlow) == Math.signum(tgtFlow)) {
                situation = InlandSituation.CROSSING_RIVER_SAME_FLOW;
                double bearingOwnToTarget = GeoUtils.trueBearing(ownLat, ownLon, tgtLat, tgtLon);
                double relBearing = ((bearingOwnToTarget - ownCog) % 360.0 + 360.0) % 360.0;
                role = (relBearing > 0.0 && relBearing < 180.0) ? OwnShipRole.GIVE_WAY : OwnShipRole.STAND_ON;
            } else {
                situation = InlandSituation.CROSSING_RIVER_OPPOSITE_FLOW;
                // 沿河分量为负（逆流方向）的船视为上行，应避让下行方向的船
                role = ownFlow < 0 ? OwnShipRole.GIVE_WAY : OwnShipRole.STAND_ON;
            }
        } else {
            situation = InlandSituation.CROSSING_RIVER_VS_ALONG_FAIRWAY;
            role = ownMode == NavigationMode.CROSSING_RIVER ? OwnShipRole.GIVE_WAY : OwnShipRole.STAND_ON;
        }

        return Optional.of(new InlandAssessment(ownReach, ownMode, tgtMode, situation, role, List.copyOf(limitations)));
    }

    private static boolean isAlong(NavigationMode mode) {
        return mode == NavigationMode.DOWNBOUND || mode == NavigationMode.UPBOUND;
    }
}
