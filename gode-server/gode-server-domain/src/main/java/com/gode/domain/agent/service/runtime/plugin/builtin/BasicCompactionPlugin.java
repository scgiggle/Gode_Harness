package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.context.*;
import com.gode.domain.agent.service.runtime.plugin.PluginContext;
import com.gode.domain.agent.service.runtime.plugin.capability.CompactionProviderPlugin;
import com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices;
import java.util.Objects;

/** 现有计量、工具结果裁剪、摘要和超限恢复策略的提供方。 */
public record BasicCompactionPlugin(ObjectMapper json) implements CompactionProviderPlugin {
    public BasicCompactionPlugin { Objects.requireNonNull(json); }
    public String id() { return "compaction-basic"; }
    public void apply(PluginContext context) {
        context.provide(RuntimeServices.COMPACTION, (llm, sessionId, provider, model, maxTokens) ->
                new CompactionCoordinator(new HeuristicTokenEstimator(json),
                        new LlmContextSummarizer(llm, provider, model, maxTokens, sessionId), new ToolResultPruner()));
    }
}
