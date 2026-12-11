package com.whut.map.map_service.llm.agent.graph.waterway;

import com.whut.map.map_service.llm.config.LlmProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;

import java.io.InputStream;

/**
 * 加载分河段下行方位表。路径为空时提供空表（所有位置按 COLREGS 处理）。
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
public class WaterwayReachTableConfig {

    private final ResourceLoader resourceLoader;
    private final LlmProperties llmProperties;

    @Bean
    public WaterwayReachTable waterwayReachTable() {
        LlmProperties.Graph graph = llmProperties.getGraph();
        String path = graph.getInlandReachTablePath();
        if (path == null || path.isBlank()) {
            return WaterwayReachTable.empty();
        }
        try (InputStream in = resourceLoader.getResource(path).getInputStream()) {
            WaterwayReachTable table = WaterwayReachTable.fromCsv(in, graph.getInlandCorridorHalfWidthMeters());
            log.info("Waterway reach table loaded: {} reaches from {}", table.reaches().size(), path);
            return table;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load waterway reach table from " + path, e);
        }
    }

    @Bean
    public NavigationModeThresholds navigationModeThresholds() {
        LlmProperties.Graph graph = llmProperties.getGraph();
        return new NavigationModeThresholds(
                graph.getInlandDownboundMaxDeg(),
                graph.getInlandCrossingMinDeg(),
                graph.getInlandCrossingMaxDeg(),
                graph.getInlandUpboundMinDeg());
    }
}
