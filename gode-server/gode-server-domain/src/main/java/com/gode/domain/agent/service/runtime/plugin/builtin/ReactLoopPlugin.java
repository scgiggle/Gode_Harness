package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.gode.domain.agent.service.runtime.ReactLoopAgent;
import com.gode.domain.agent.service.runtime.agent.AgentLoopPlugin;
import com.gode.domain.agent.service.runtime.plugin.PluginContext;
import java.util.Set;
import com.gode.domain.agent.service.runtime.plugin.service.*;

/** 默认 ReAct 执行流程的提供方；聊天入口不直接构造或引用具体 Loop。 */
public record ReactLoopPlugin(Set<String> dependencies) implements AgentLoopPlugin {
    public ReactLoopPlugin() { this(Set.of()); }
    public ReactLoopPlugin {
        dependencies = Set.copyOf(dependencies);
    }
    @Override public String id() { return "react-loop"; }
    @Override public Set<ServiceKey<?>> requiredServices() { return Set.of(RuntimeServices.COMPACTION, RuntimeServices.TELEMETRY); }

    @Override public void apply(PluginContext context) {
        var compactions = context.require(RuntimeServices.COMPACTION);
        var telemetry = context.require(RuntimeServices.TELEMETRY);
        context.registerAgentFactory(creation -> {
            var compaction = creation.compaction();
            var coordinator = compaction == null ? null : compactions.create(creation.llm(), creation.session().sessionId(),
                    creation.options().provider(), creation.options().model(), compaction.summaryMaxTokens());
            return new ReactLoopAgent(creation.agentId(), creation.userId(), creation.options(), creation.session(),
                    creation.llm(), creation.tools(), coordinator, compaction == null ? null : compaction.budget(),
                    creation.modelContexts(), telemetry);
        });
    }
}
