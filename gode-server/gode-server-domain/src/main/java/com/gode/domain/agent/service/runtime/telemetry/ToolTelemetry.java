package com.gode.domain.agent.service.runtime.telemetry;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Operation;
import com.gode.domain.agent.model.valobj.llm.TokenUsage;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** 工具阶段的安全观察。只记录分类和身份，不记录参数、正文、异常消息。 */
public final class ToolTelemetry {
    private ToolTelemetry() {}

    /** plan 在整批开始时捕获工具；到执行阶段才解析父操作，不改变原工具快照。 */
    public static Operation deferredParent(Supplier<Operation> parent) {
        return new Operation() {
            public Operation child(IRuntimeTelemetry.Kind kind, Map<String, Object> attributes) {
                return SafeRuntimeTelemetry.child(parent.get(), kind, attributes);
            }
            public void attribute(String name, Object value) {}
            public void firstOutput() {}
            public void usage(TokenUsage usage) {}
            public void finish(String outcome, String errorType) {}
        };
    }

    public static Operation start(ToolExecutionContext context, IRuntimeTelemetry.Kind kind, Map<String, Object> attrs) {
        return SafeRuntimeTelemetry.child(context.toolObservation(), kind, attrs);
    }

    public static Map<String, Object> attributes(String name, String callId, String phase) {
        return Map.of("tool.name", name, "tool.call.id", callId, "gode.tool.phase", phase);
    }

    public static void failure(Operation operation, Throwable failure) {
        operation.finish(TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error",
                TelemetryLlmCall.failureType(failure));
    }

    public static <T> T sync(Operation operation, Supplier<T> action, BiConsumer<Operation, T> finish) {
        try {
            T value = action.get();
            finish.accept(operation, value);
            return value;
        } catch (RuntimeException | Error failure) {
            failure(operation, failure);
            throw failure;
        }
    }

    public static <T> CompletionStage<T> track(Operation operation, Supplier<CompletionStage<T>> action,
            BiConsumer<Operation, T> finish) {
        try {
            return Objects.requireNonNull(action.get(), "null observed stage").whenComplete((value, failure) -> {
                if (failure != null) failure(operation, failure);
                else {
                    try { finish.accept(operation, value); }
                    catch (RuntimeException | Error invalidResult) {
                        failure(operation, invalidResult);
                        throw invalidResult;
                    }
                }
            });
        } catch (RuntimeException failure) {
            failure(operation, failure);
            return CompletableFuture.failedFuture(failure);
        } catch (Error fatal) {
            failure(operation, fatal);
            throw fatal;
        }
    }

    public static CompletionStage<ToolExecutionResult> result(Operation operation,
            Supplier<CompletionStage<ToolExecutionResult>> action) {
        return track(operation, action, TelemetryToolRuntime::finishTool);
    }

    /** 隐藏类的 /0x... 后缀不稳定；仅作 Trace 属性，不作为指标标签。 */
    public static String componentName(Object component) {
        return component.getClass().getName().split("/", 2)[0];
    }
}
