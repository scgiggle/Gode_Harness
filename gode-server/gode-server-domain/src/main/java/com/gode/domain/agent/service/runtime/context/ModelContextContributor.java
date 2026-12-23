package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.service.runtime.session.SessionLog;

/** 请求前的上下文扩展；模型可见内容必须先追加到当前会话日志。 */
@FunctionalInterface
public interface ModelContextContributor {
    void contribute(SessionLog session, ToolExecutionContext context, CancellationToken cancellation);
    /** At a complete tool-group boundary, optionally await background work and append its notification. */
    default boolean beforeTurnEnd(SessionLog session, ToolExecutionContext context, CancellationToken cancellation) { return false; }
}
