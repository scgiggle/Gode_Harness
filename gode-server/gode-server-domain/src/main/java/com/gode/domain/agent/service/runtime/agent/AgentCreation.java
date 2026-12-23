package com.gode.domain.agent.service.runtime.agent;

import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.adapter.port.IToolRuntimePort;
import com.gode.domain.agent.model.valobj.context.AutomaticCompactionOptions;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import java.util.Objects;

/** 应用层提供的可信身份、会话及运行依赖；恢复历史后使用同一入口绑定新的执行器。 */
public record AgentCreation(String agentId, String userId, SessionLog session, AgentOptions options,
        ILlmRuntimePort llm, IToolRuntimePort tools, AutomaticCompactionOptions compaction,
        ModelContextRegistry modelContexts,
        com.gode.domain.agent.service.runtime.scope.AgentCapabilityScope scope) {
    public AgentCreation(String agentId, String userId, SessionLog session, AgentOptions options,
            ILlmRuntimePort llm, IToolRuntimePort tools, AutomaticCompactionOptions compaction, ModelContextRegistry modelContexts) {
        this(agentId, userId, session, options, llm, tools, compaction, modelContexts, null);
    }
    public AgentCreation {
        if (Objects.requireNonNull(agentId, "agentId").isBlank()
                || Objects.requireNonNull(userId, "userId").isBlank())
            throw new IllegalArgumentException("Agent and user identities must not be blank");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(llm, "llm");
        Objects.requireNonNull(tools, "tools");
        Objects.requireNonNull(modelContexts, "modelContexts");
    }
}
