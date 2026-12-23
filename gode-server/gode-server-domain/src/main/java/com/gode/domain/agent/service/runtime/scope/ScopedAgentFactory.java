package com.gode.domain.agent.service.runtime.scope;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.context.AutomaticCompactionOptions;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.service.runtime.agent.*;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.subagent.SubagentService;
import java.util.UUID;

/** Application entry point: one isolated capability lifetime per Agent handle, even during model rebinding. */
public final class ScopedAgentFactory {
    private final AgentCapabilityScope root;
    private final AgentRegistry agents;
    private final ObjectMapper json;
    private final IToolApprovalPort approvals;
    private final SubagentService subagents;
    public ScopedAgentFactory(AgentCapabilityScope root, AgentRegistry agents, ObjectMapper json,
            IToolApprovalPort approvals, SubagentService subagents) {
        this.root = root; this.agents = agents; this.json = json; this.approvals = approvals; this.subagents = subagents;
    }
    public AgentHandle create(String agentId, String userId, SessionLog session, AgentOptions options,
            ILlmRuntimePort llm, AutomaticCompactionOptions compaction) {
        var scope = root.child("agent-" + UUID.randomUUID(), null);
        AgentHandle handle = null;
        try {
            var creation = new AgentCreation(agentId, userId, session, options, llm,
                    scope.runtime(json, approvals, agentId, userId, session.sessionId()), compaction, scope.prompts(), scope);
            handle = agents.create(creation);
            if (subagents != null) subagents.bind(creation, scope, 0);
            return handle;
        } catch (RuntimeException | Error failure) {
            try { if (handle != null) handle.close(); else scope.close(); }
            catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
}
