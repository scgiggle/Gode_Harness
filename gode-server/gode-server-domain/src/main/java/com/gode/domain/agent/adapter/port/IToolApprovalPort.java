package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.approval.ApprovalOutcome;
import com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation;
import java.util.concurrent.*;

/** 无应答者时不放行。实现必须先持久化决定，再完成允许结果。 */
@FunctionalInterface
public interface IToolApprovalPort {
    IToolApprovalPort UNAVAILABLE = (invocation, reason) -> CompletableFuture.completedFuture(ApprovalOutcome.UNAVAILABLE);
    CompletionStage<ApprovalOutcome> request(ToolInvocation invocation, String reason);
}
