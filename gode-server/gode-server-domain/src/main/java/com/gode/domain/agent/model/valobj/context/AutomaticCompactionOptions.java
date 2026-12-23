package com.gode.domain.agent.model.valobj.context;

import java.util.Objects;

/** 自动压缩的显式配置；未提供该配置时保持原有 Loop 行为。 */
public record AutomaticCompactionOptions(
        CompactionBudget budget,
        int summaryMaxTokens
) {

    public AutomaticCompactionOptions {
        Objects.requireNonNull(budget, "budget");
        if (summaryMaxTokens <= 0) {
            throw new IllegalArgumentException("summaryMaxTokens must be positive");
        }
        if (budget.reservedOutputTokens() < summaryMaxTokens) {
            throw new IllegalArgumentException(
                    "Output reservation must cover the summary output limit"
            );
        }
    }
}
