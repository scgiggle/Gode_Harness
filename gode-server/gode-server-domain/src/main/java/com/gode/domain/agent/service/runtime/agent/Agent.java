package com.gode.domain.agent.service.runtime.agent;

import com.gode.domain.agent.model.valobj.runtime.AgentInput;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.session.TurnEndReason;

/** 与执行流程无关的会话入口；生命周期由创建它的 AgentHandle 持有。 */
public interface Agent {
    String sessionId();

    /** 阻塞执行一轮；同一会话同时只允许一轮，实时通知使用统一监听接口。 */
    TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener);

    default TurnEndReason runTurn(AgentInput input, CancellationToken cancellation, AgentListener listener) {
        return runTurn(input.legacyMessage(), cancellation, listener);
    }

    /** 可替换 Loop 可选择接收单次运行观察信息；默认不改变其执行行为。 */
    default TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener,
            com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
        return runTurn(input, cancellation, listener);
    }

    default TurnEndReason runTurn(Message.User input, CancellationToken cancellation) {
        return runTurn(input, cancellation, AgentListener.NONE);
    }

    /** 协作取消当前轮，不关闭会话，允许收尾后继续对话。 */
    void cancel();

    /** 补充输入，在下一模型步骤边界领取；已准备的请求不会被修改。 */
    default void steer(Message.User input) { throw new UnsupportedOperationException("This Loop does not support steering"); }
    default void steer(AgentInput input) { steer(input.legacyMessage()); }
}
