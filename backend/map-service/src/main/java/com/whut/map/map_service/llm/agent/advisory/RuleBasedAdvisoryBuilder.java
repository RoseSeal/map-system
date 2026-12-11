package com.whut.map.map_service.llm.agent.advisory;

import com.whut.map.map_service.llm.agent.AgentSnapshot;
import java.util.Optional;

/**
 * ADR-018 §3: stateless rule-based advisory generator used as fallback when the
 * agent fails to produce a model advisory. Implementation arrives in Step 3.
 */
public final class RuleBasedAdvisoryBuilder {

    private RuleBasedAdvisoryBuilder() {
    }

    public static Optional<AdvisoryOutputParser.ParsedAdvisory> build(
            AgentSnapshot snapshot, int tcpaThresholdSeconds, String cause) {
        return Optional.empty();
    }
}
