package com.gode.infrastructure.adapter.llm.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.plugin.PluginContext;
import com.gode.domain.agent.service.runtime.plugin.capability.ModelProviderPlugin;
import com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices;
import com.gode.infrastructure.adapter.llm.chatcompletions.ChatCompletionsRuntimeFactory;
import java.util.Objects;
import java.util.concurrent.Executors;

/** 模型协议及其线程池的所有者；依赖插件先退出，然后撤销服务并释放线程池。 */
public record ChatCompletionsModelPlugin(ObjectMapper json, int ioThreads) implements ModelProviderPlugin {
    public ChatCompletionsModelPlugin {
        Objects.requireNonNull(json);
        if (ioThreads < 1 || ioThreads > 64) throw new IllegalArgumentException("Model IO threads must be 1..64");
    }
    public String id() { return "chat-completions"; }
    public void apply(PluginContext context) {
        var io = Executors.newFixedThreadPool(ioThreads);
        context.onDispose(io::shutdownNow);
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        context.onDispose(scheduler::shutdownNow);
        var factory = new ChatCompletionsRuntimeFactory(json, io, scheduler);
        context.onDispose(factory::close);
        context.provide(RuntimeServices.MODEL, factory);
    }
}
