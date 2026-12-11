package com.whut.map.map_service.llm.agent.graph;

/**
 * 规则体系。规则库中每条规则属于一个体系，查询时按本船所在水域选择体系。
 */
public enum RuleRegime {
    /** 《1972 年国际海上避碰规则》，用于海区及不在内河河段表内的位置。 */
    COLREGS,
    /** 《中华人民共和国内河避碰规则》（1991，2003 修正）。 */
    CN_INLAND,
    /** 《长江干线安徽至四川段船舶航行规则》（2025）。条目需分道、横驶区、支汊口等多边形，当前只入库不匹配。 */
    CN_YANGTZE_2025
}
