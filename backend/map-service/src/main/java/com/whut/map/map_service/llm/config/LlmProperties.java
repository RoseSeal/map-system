package com.whut.map.map_service.llm.config;

import com.whut.map.map_service.llm.client.LlmProvider;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    private boolean enabled = false;
    private long timeoutMs = 5000L;
    private int maxTargetsPerCall = 1;
    private int chatContextMaxTargets = 5;
    private int cooldownSeconds = 5;
    private boolean fallbackTemplateEnabled = true;
    private int conversationMaxTurns = 10;
    private long conversationTtlMinutes = 30L; // 负数表示不自动清理
    private long conversationEvictIntervalMs = 60_000L;
    private int conversationTokenBudget = 6000;
    private boolean agentModeEnabled = false;
    private long agentChatTimeoutMs = 18_000L;

    // Legacy global provider selector. Task-level selectors take precedence.
    private LlmProvider provider;
    private LlmProvider explanationProvider;
    private LlmProvider chatProvider;

    private ProviderProperties gemini = new ProviderProperties();
    private ProviderProperties zhipu = new ProviderProperties();
    private Advisory advisory = new Advisory();
    private Graph graph = new Graph();

    @Data
    public static class ProviderProperties {
        private String apiKey;
        private String model;
        // Optional endpoint override; currently honored by the Zhipu client only.
        private String baseUrl;
        private ProxyProperties proxy = new ProxyProperties();
        private RetryProperties retry = new RetryProperties();
    }

    @Data
    public static class ProxyProperties {
        private boolean enabled = false;
        private String host;
        private Integer port;
        private String scheme = "http";
    }

    @Data
    public static class RetryProperties {
        private int maxRetries = 2;
        private long initialBackoffMs = 1000L;
    }

    @Data
    public static class Advisory {
        private boolean enabled = false;
        private int tcpaThresholdSeconds = 300;
        private int snapshotStalenessThreshold = 5;
        private int maxIterations = 10;
        private int maxSnapshotVersionLag = 5;
        private int validSeconds = 120;
        private boolean encounterDedupEnabled = true;
        private int encounterClearSeconds = 30;
        private int retryInitialSeconds = 30;
        private int retryMaxSeconds = 120;
        // ADR-018: renewal / withdrawal and rule-based fallback, off by default.
        private boolean renewalEnabled = false;
        private int renewalLeadSeconds = 20;
        private boolean fallbackEnabled = false;
        private int fallbackValidSeconds = 150;
    }

    @Data
    public static class Graph {
        private boolean enabled = false;
        private String resourcePath = "classpath:colregs/rules.json";
        /** 内河规则库（《内河避碰规则》及长江航行规则条目）；为空则不加载。 */
        private String inlandResourcePath = "classpath:regulations/cn-inland-rules.json";
        /** 分河段下行方位表；为空则所有位置都按 COLREGS 处理。 */
        private String inlandReachTablePath = "classpath:waterway/wuhan-reaches.csv";
        /** 位置到河段中心线的距离不超过该值（米）时视为在内河河段内。 */
        private double inlandCorridorHalfWidthMeters = 1500.0;
        /** 航行方式判定阈值（度），暂定值，见论文条目表第 6.2 节。 */
        private double inlandDownboundMaxDeg = 30.0;
        private double inlandCrossingMinDeg = 60.0;
        private double inlandCrossingMaxDeg = 120.0;
        private double inlandUpboundMinDeg = 150.0;
    }

    public LlmProvider resolveExplanationProvider() {
        if (explanationProvider != null) {
            return explanationProvider;
        }
        if (provider != null) {
            return provider;
        }
        return LlmProvider.ZHIPU;
    }

    public LlmProvider resolveChatProvider() {
        if (chatProvider != null) {
            return chatProvider;
        }
        if (provider != null) {
            return provider;
        }
        return LlmProvider.GEMINI;
    }
}
