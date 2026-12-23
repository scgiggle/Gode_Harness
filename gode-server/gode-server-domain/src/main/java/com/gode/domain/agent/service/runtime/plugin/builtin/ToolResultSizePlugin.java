package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.IToolOutputStore;
import com.gode.domain.agent.service.runtime.context.HeuristicTokenEstimator;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.tool.output.*;

/** 同一插件负责结果保留策略与恢复读取工具，启停沿用现有生命周期。 */
public record ToolResultSizePlugin(IToolOutputStore store, ObjectMapper json, int maxInlineTokens) implements HarnessPlugin {
    @Override public String id() { return "tool-result-size"; }
    @Override public void apply(PluginContext context) {
        context.interceptTools(new ToolResultSizePolicy(store, new HeuristicTokenEstimator(json), maxInlineTokens));
        context.register(new ReadToolResultTool(store, json, maxInlineTokens));
    }
}
