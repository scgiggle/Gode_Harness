package com.gode.domain.agent.model.valobj.tool;

import java.util.Objects;

/**
 * 后端提供的工具执行上下文。
 * 身份信息应来自已经验证的会话，而不是模型生成的工具参数。
 */
public record ToolExecutionContext(
        String agentId,
        String userId,
        String sessionId,
        long turn,
        long step,
        com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Operation observation,
        com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Operation toolObservation
) {

    public ToolExecutionContext(String agentId, String userId, String sessionId, long turn, long step) {
        this(agentId, userId, sessionId, turn, step, com.gode.domain.agent.adapter.port.IRuntimeTelemetry.NONE);
    }

    /** observation 保持步骤级语义，供子 Agent Link 使用；工具内部阶段使用 toolObservation。 */
    public ToolExecutionContext(String agentId, String userId, String sessionId, long turn, long step,
            com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Operation observation) {
        this(agentId, userId, sessionId, turn, step, observation, observation);
    }

    public ToolExecutionContext withToolObservation(com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Operation parent) {
        return new ToolExecutionContext(agentId, userId, sessionId, turn, step, observation, parent);
    }

    public ToolExecutionContext {
        requireText(agentId, "agentId");
        requireText(userId, "userId");
        requireText(sessionId, "sessionId");
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(toolObservation, "toolObservation");

        if (turn < 0 || step < 0) {
            throw new IllegalArgumentException("turn and step must not be negative");
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);

        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
