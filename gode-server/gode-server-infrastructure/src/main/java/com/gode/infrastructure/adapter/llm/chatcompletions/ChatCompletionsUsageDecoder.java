package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.model.valobj.llm.TokenUsage;

import java.util.Optional;

/**
 * 将 Chat Completions 的 usage 转换为内部 token 用量。
 *
 * 内部 inputTokens 表示未缓存输入，缓存读写单独记录。
 */
public final class ChatCompletionsUsageDecoder {

    /**
     * 是否允许在计算未缓存输入时，将缺失的缓存计数按零处理。
     *
     * 只有确认服务端符合这个约定时才启用。
     * 即使启用，缺失字段在返回值中仍保留 null，表示未直接报告。
     */
    private final boolean assumeMissingCacheCountsAreZero;

    public ChatCompletionsUsageDecoder(
            boolean assumeMissingCacheCountsAreZero
    ) {
        this.assumeMissingCacheCountsAreZero =
                assumeMissingCacheCountsAreZero;
    }

    /**
     * @param usage 事件中的 usage 字段，而不是整个事件
     * @return 没有 usage，或者无法按当前策略拆分缓存用量时返回空
     */
    public Optional<TokenUsage> decode(JsonNode usage) {
        if (usage == null || usage.isNull() || usage.isMissingNode()) {
            return Optional.empty();
        }

        if (!usage.isObject()) {
            throw new IllegalArgumentException(
                    "usage must be a JSON object"
            );
        }

        long promptTokens = requiredCount(usage, "prompt_tokens");
        long outputTokens = requiredCount(usage, "completion_tokens");
        Long totalTokens = optionalCount(usage, "total_tokens");

        JsonNode promptDetails = details(
                usage,
                "prompt_tokens_details"
        );

        JsonNode completionDetails = details(
                usage,
                "completion_tokens_details"
        );

        Long cacheReadTokens = optionalCount(
                promptDetails,
                "cached_tokens"
        );
        // DeepSeek 使用顶层缓存字段；优先采用标准 Chat Completions 明细。
        Long deepSeekHit = optionalCount(usage, "prompt_cache_hit_tokens");
        Long deepSeekMiss = optionalCount(usage, "prompt_cache_miss_tokens");
        if (cacheReadTokens == null) cacheReadTokens = deepSeekHit;
        if (deepSeekHit != null && deepSeekMiss != null
                && (deepSeekHit > promptTokens || deepSeekMiss != promptTokens - deepSeekHit)) {
            throw new IllegalArgumentException("DeepSeek cache counts do not match prompt_tokens");
        }

        Long cacheWriteTokens = optionalCount(
                promptDetails,
                "cache_write_tokens"
        );

        Long reasoningTokens = optionalCount(
                completionDetails,
                "reasoning_tokens"
        );

        if (reasoningTokens != null && reasoningTokens > outputTokens) {
            throw new IllegalArgumentException(
                    "reasoning_tokens exceeds completion_tokens"
            );
        }

        // 明细缺失不等于明确为零。
        // 严格模式下不构造无法准确拆分的内部用量。
        if (!assumeMissingCacheCountsAreZero
                && (cacheReadTokens == null || cacheWriteTokens == null)) {
            return Optional.empty();
        }

        long cacheRead = cacheReadTokens == null
                ? 0L
                : cacheReadTokens;

        long cacheWrite = cacheWriteTokens == null
                ? 0L
                : cacheWriteTokens;

        if (cacheRead > promptTokens
                || cacheWrite > promptTokens - cacheRead) {
            throw new IllegalArgumentException(
                    "Cached input exceeds prompt_tokens"
            );
        }

        long inputTokens = promptTokens - cacheRead - cacheWrite;

        return Optional.of(new TokenUsage(
                inputTokens,
                outputTokens,
                totalTokens,
                cacheReadTokens,
                cacheWriteTokens,
                reasoningTokens
        ));
    }

    private JsonNode details(JsonNode usage, String field) {
        JsonNode value = usage.path(field);

        if (!value.isMissingNode()
                && !value.isNull()
                && !value.isObject()) {
            throw new IllegalArgumentException(
                    field + " must be a JSON object"
            );
        }

        return value;
    }

    private long requiredCount(JsonNode parent, String field) {
        Long value = optionalCount(parent, field);

        if (value == null) {
            throw new IllegalArgumentException(
                    "Missing required token count: " + field
            );
        }

        return value;
    }

    private Long optionalCount(JsonNode parent, String field) {
        JsonNode value = parent.path(field);

        if (value.isMissingNode() || value.isNull()) {
            return null;
        }

        if (!value.isIntegralNumber()
                || !value.canConvertToLong()
                || value.longValue() < 0) {
            throw new IllegalArgumentException(
                    field + " must be a non-negative long integer"
            );
        }

        return value.longValue();
    }
}
