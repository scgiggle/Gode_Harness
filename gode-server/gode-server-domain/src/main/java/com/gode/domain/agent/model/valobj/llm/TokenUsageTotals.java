package com.gode.domain.agent.model.valobj.llm;

/** 已报告用量的汇总值；缺失调用和缺失缓存字段不会补成零。 */
public record TokenUsageTotals(int calls, int reportedCalls, long inputTokens, long outputTokens, long totalTokens,
                              Long cacheReadTokens, Long cacheWriteTokens, Long reasoningTokens,
                              int cacheReportedCalls, boolean legacyUntracked) {
    public TokenUsageTotals {
        if (calls < 0 || reportedCalls < 0 || reportedCalls > calls || cacheReportedCalls < 0
                || cacheReportedCalls > reportedCalls || inputTokens < 0 || outputTokens < 0
                || totalTokens != Math.addExact(inputTokens, outputTokens))
            throw new IllegalArgumentException("Invalid token usage totals");
        if (cacheReadTokens != null && (cacheReadTokens < 0 || cacheReadTokens > inputTokens)
                || cacheWriteTokens != null && (cacheWriteTokens < 0 || cacheWriteTokens > inputTokens)
                || reasoningTokens != null && (reasoningTokens < 0 || reasoningTokens > outputTokens))
            throw new IllegalArgumentException("Invalid token usage details");
    }
}
