package com.gode.domain.agent.model.valobj.runtime;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry.TraceReference;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 单次运行的可信监控身份；不写入模型消息，不沿用上一次子任务的追踪。 */
public record AgentRunObservation(String parentSessionId, String taskId, String parentCallId,
                                  TraceReference initiator) {
    public static final AgentRunObservation ROOT = new AgentRunObservation("", "", "", null);

    public AgentRunObservation {
        Objects.requireNonNull(parentSessionId);
        Objects.requireNonNull(taskId);
        Objects.requireNonNull(parentCallId);
        if (parentSessionId.isBlank() != taskId.isBlank())
            throw new IllegalArgumentException("Child observation needs parent session and task identities");
    }

    public Map<String, Object> attributes() {
        if (taskId.isEmpty()) return Map.of("agent.role", "root");
        return Map.of("agent.role", "subagent", "parent.session.id", parentSessionId,
                "subagent.task.id", taskId, "parent.tool.call.id", parentCallId,
                "parent.trace.id", initiator == null ? "" : initiator.traceId());
    }

    public List<TraceReference> links() { return initiator == null ? List.of() : List.of(initiator); }
}
