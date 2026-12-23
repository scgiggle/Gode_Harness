package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import java.util.concurrent.CompletionStage;

/** 一次调用的原工具身份快照。策略有序执行，仅 dispatch 阶段允许重叠。 */
public interface ToolCallPlan {
    boolean isConcurrencySafe();
    CompletionStage<Prepared> prepare();

    interface Prepared {
        /** 前置检查已经短路时为 false；取消或停用仍可能在派发瞬间阻止执行。 */
        default boolean isDispatchAllowed() { return true; }
        /** 派发一次执行体；返回值表示执行体已经结算，尚未应用后置策略。 */
        CompletionStage<ToolExecutionResult> dispatch();
        /** 由调度线程按模型顺序调用，完成后置策略、正文保留和最终监听通知。 */
        default CompletionStage<ToolExecutionResult> complete(ToolExecutionResult result) {
            return java.util.concurrent.CompletableFuture.completedFuture(result);
        }
        default CompletionStage<ToolExecutionResult> execute() {
            return dispatch().thenCompose(this::complete);
        }
    }
}
