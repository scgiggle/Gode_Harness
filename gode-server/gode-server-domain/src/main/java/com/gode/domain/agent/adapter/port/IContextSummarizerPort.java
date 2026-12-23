package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.context.SummarizationInput;
import com.gode.domain.agent.model.valobj.context.SummaryResult;

import java.util.concurrent.CompletionStage;

/**
 * 异步生成上下文摘要，不修改会话日志。
 * 实现方须响应取消信号，并将调用失败、取消或输出截断作为失败处理，
 * 不能返回成功摘要；provider、model 和输出上限由实现方配置。
 */
@FunctionalInterface
public interface IContextSummarizerPort {

    CompletionStage<SummaryResult> summarize(
            SummarizationInput input,
            CancellationToken cancellation
    );

    default CompletionStage<SummaryResult> summarize(SummarizationInput input, CancellationToken cancellation,
            IRuntimeTelemetry telemetry, IRuntimeTelemetry.Operation parent) {
        return summarize(input, cancellation);
    }
}
