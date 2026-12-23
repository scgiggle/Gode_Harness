package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;

import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * Loop 使用的工具运行接口。
 */
public interface IToolRuntimePort {

    /** 未实现调度能力的运行层默认独占，兼容原有适配器。 */
    default ToolCallPlan plan(ToolCallBlock call, ToolExecutionContext context,
            CancellationToken cancellation) {
        return new ToolCallPlan() {
            public boolean isConcurrencySafe() { return false; }
            public CompletionStage<Prepared> prepare() {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        () -> execute(call, context, cancellation));
            }
        };
    }

    /**
     * 获取当前上下文可提供给模型的工具定义。
     * 工具定义的可见性不替代执行时的权限检查。
     */
    List<ToolSchema> schemas(ToolExecutionContext context);

    /**
     * 执行一次模型提出的工具调用。
     *
     * <p>实现方负责查找工具、解析和验证参数、检查执行权限，以及响应取消信号。
     * 普通工具失败作为错误结果返回；调度异常等无法正常返回结果的情况，
     * 通过异步异常传播。返回的异步结果应在工具执行结束或明确结算后完成。</p>
     */
    CompletionStage<ToolExecutionResult> execute(
            ToolCallBlock call,
            ToolExecutionContext context,
            CancellationToken cancellation
    );
}
