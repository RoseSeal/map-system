package com.whut.map.map_service.llm.agent.graph.waterway;

import com.whut.map.map_service.llm.agent.graph.InlandSituation;
import com.whut.map.map_service.risk.engine.encounter.OwnShipRole;

import java.util.List;

/**
 * 本船相对一艘目标在内河河段中的态势判定结果。
 *
 * @param reach        本船所在河段
 * @param ownMode      本船航行方式
 * @param targetMode   目标航行方式（按目标所在河段判定；目标不在表内时用本船所在河段）
 * @param situation    内河会遇态势
 * @param ownShipRole  本船角色；无规定时为 NOT_APPLICABLE，无法判定时为 UNKNOWN
 * @param limitations  判定的局限，原样透传给工具结果
 */
public record InlandAssessment(
        WaterwayReach reach,
        NavigationMode ownMode,
        NavigationMode targetMode,
        InlandSituation situation,
        OwnShipRole ownShipRole,
        List<String> limitations
) {}
