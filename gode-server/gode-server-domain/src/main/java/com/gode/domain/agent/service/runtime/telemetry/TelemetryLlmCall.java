package com.gode.domain.agent.service.runtime.telemetry;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.service.runtime.llm.LlmStreamSubscriber;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 聊天与摘要共用的单次模型计量；等待真正的订阅结果，取消和异常只结算一次。 */
public final class TelemetryLlmCall {
    private TelemetryLlmCall() {}

    public static CompletionStage<LlmCallResult> collect(ILlmRuntimePort llm, GenerateOptions request,
            CancellationToken cancellation, Consumer<StreamChunk> observer, IRuntimeTelemetry telemetry,
            IRuntimeTelemetry.Operation parent, String purpose, int attempt) {
        telemetry = SafeRuntimeTelemetry.wrap(telemetry);
        var operation = telemetry.start(IRuntimeTelemetry.Kind.MODEL, parent, Map.of(
                "gen_ai.provider.name", request.provider(), "gen_ai.request.model", request.model(),
                "gode.model.purpose", purpose, "gode.model.attempt", attempt));
        operation.modelRequest(request);
        LlmStreamSubscriber subscriber;
        try {
            subscriber = new LlmStreamSubscriber(cancellation, chunk -> {
                if (isOutput(chunk)) operation.firstOutput();
                if (chunk instanceof StreamChunk.TextDelta text && !text.text().isEmpty()) operation.firstText();
                if (chunk instanceof StreamChunk.Usage usage) operation.usage(usage.usage());
                operation.modelChunk(chunk);
                observer.accept(chunk);
            });
        } catch (RuntimeException | Error failure) {
            operation.finish(isCancellation(failure) ? "cancelled" : "error", failureType(failure));
            throw failure;
        }
        try { subscriber.subscribeTo(llm.stream(request, cancellation, operation)); }
        catch (RuntimeException failure) { subscriber.onError(failure); }
        catch (Error fatal) { subscriber.onError(fatal); operation.finish("error", failureType(fatal)); throw fatal; }
        return subscriber.result().whenComplete((result, failure) -> {
            if (failure != null) {
                operation.finish(isCancellation(failure) ? "cancelled" : "error", failureType(failure));
            } else {
                operation.modelResult(result);
                operation.usage(result.usage());
                operation.attribute("gen_ai.response.finish_reason", result.finish().kind());
                if (result.finish() instanceof FinishReason.Error error) operation.finish("error", error.failure().code());
                else if (result.finish() instanceof FinishReason.Aborted) operation.finish("cancelled", null);
                else operation.finish("success", null);
            }
        });
    }

    private static boolean isOutput(StreamChunk chunk) {
        return chunk instanceof StreamChunk.TextDelta text && !text.text().isEmpty()
                || chunk instanceof StreamChunk.ReasoningDelta reasoning && !reasoning.text().isEmpty()
                || chunk instanceof StreamChunk.ToolCallDelta tool && (!tool.argumentsDelta().isEmpty()
                    || tool.name() != null && !tool.name().isEmpty());
    }
    public static boolean isCancellation(Throwable failure) {
        return unwrap(failure) instanceof CancellationException;
    }
    public static String failureType(Throwable failure) { return unwrap(failure).getClass().getSimpleName(); }
    private static Throwable unwrap(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException) && failure.getCause() != null)
            failure = failure.getCause();
        return failure;
    }
}
