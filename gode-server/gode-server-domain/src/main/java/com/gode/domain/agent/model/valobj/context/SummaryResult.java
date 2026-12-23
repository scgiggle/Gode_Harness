package com.gode.domain.agent.model.valobj.context;

import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.llm.TokenUsage;

import java.util.List;
import java.util.Objects;

/**
 * 成功生成的文本摘要及调用信息。
 * maxTokens 是本次调用的输出上限；usage 在服务商未提供时允许为 null。
 */
public record SummaryResult(
        List<TextBlock> summary,
        String provider,
        String model,
        int maxTokens,
        TokenUsage usage
) {

    public SummaryResult {
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(model, "model");

        summary = List.copyOf(summary);

        if (summary.stream().noneMatch(
                block -> !block.text().isBlank()
        )) {
            throw new IllegalArgumentException(
                    "Summary must contain nonblank text"
            );
        }

        if (provider.isBlank() || model.isBlank()) {
            throw new IllegalArgumentException(
                    "Provider and model must not be blank"
            );
        }

        if (maxTokens <= 0) {
            throw new IllegalArgumentException(
                    "maxTokens must be positive"
            );
        }
    }
}
