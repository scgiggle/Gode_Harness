package com.gode.domain.agent.service.runtime.tool.intercept;

import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.model.valobj.tool.intercept.*;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 可异步决策的工具策略；需要响应原始取消信号，拥有的异步工作结束后才能完成。 */
public interface ToolExecutionInterceptor {
    default CompletionStage<PreToolDecision> before(ToolInvocation invocation) {
        return CompletableFuture.completedFuture(PreToolDecision.allow());
    }

    /** 收到上一个后置策略处理后的结果，包括可恢复的工具错误。 */
    default CompletionStage<PostToolDecision> after(ToolInvocation invocation, ToolExecutionResult result) {
        return CompletableFuture.completedFuture(PostToolDecision.accept());
    }

    /** 所有后置决策及取消结算完成后处理正文；只改变正文，不改变执行结果身份。
     * 用于可恢复的大小管理，失败时流水线保留处理前正文。 */
    default CompletionStage<List<ContentBlock>> retain(ToolInvocation invocation, ToolExecutionResult result) {
        return CompletableFuture.completedFuture(result.content());
    }
}
