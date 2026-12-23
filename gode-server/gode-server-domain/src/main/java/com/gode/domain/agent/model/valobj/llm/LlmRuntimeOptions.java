package com.gode.domain.agent.model.valobj.llm;

import java.util.Objects;

/** 模型连接与协议选项；不进入会话消息，日志中隐藏凭据。 */
public record LlmRuntimeOptions(LlmConnectionOptions connection, String maxTokensField, boolean includeUsage,
        boolean replayReasoning, boolean assumeMissingCacheCountsAreZero) {
    public LlmRuntimeOptions {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(maxTokensField, "maxTokensField");
    }
}
