package com.gode.domain.agent.service.runtime.agent;

import com.gode.domain.agent.model.valobj.runtime.AgentInput;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.session.TurnEndReason;

/** Loop 提供的执行实现；公共 Agent 的运行互斥、取消和释放由框架统一处理。 */
@FunctionalInterface
public interface AgentDriver extends AutoCloseable {
    TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener);

    default TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener,
            com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
        return runTurn(input, cancellation, listener);
    }

    default void steer(Message.User input) { throw new UnsupportedOperationException("This Loop does not support steering"); }

    default TurnEndReason runTurn(AgentInput input, CancellationToken cancellation, AgentListener listener,
            com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
        return runTurn(input.legacyMessage(), cancellation, listener, observation);
    }
    default void steer(AgentInput input) { steer(input.legacyMessage()); }

    /** 所有执行收尾后调用一次；不得关闭应用共享的模型、工具或日志存储。 */
    @Override
    default void close() {}
}
