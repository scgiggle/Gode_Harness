package com.gode.domain.agent.service.runtime.telemetry;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** 仅包裹执行体，不改变调度、审批及结果的有序提交。父操作按调用 ID 显式寻找。 */
public final class TelemetryToolRuntime implements IToolRuntimePort {
    private final IToolRuntimePort delegate;
    private final IRuntimeTelemetry telemetry;
    private final Function<String, IRuntimeTelemetry.Operation> parents;
    public TelemetryToolRuntime(IToolRuntimePort delegate, IRuntimeTelemetry telemetry,
            Function<String, IRuntimeTelemetry.Operation> parents) {
        this.delegate = delegate; this.telemetry = SafeRuntimeTelemetry.wrap(telemetry); this.parents = parents;
    }
    public List<ToolSchema> schemas(ToolExecutionContext context) { return delegate.schemas(context); }
    public CompletionStage<ToolExecutionResult> execute(ToolCallBlock call, ToolExecutionContext context, CancellationToken cancel) {
        return plan(call, context, cancel).prepare().thenCompose(ToolCallPlan.Prepared::execute);
    }
    public ToolCallPlan plan(ToolCallBlock call, ToolExecutionContext context, CancellationToken cancel) {
        var observedContext = context.withToolObservation(ToolTelemetry.deferredParent(() -> parents.apply(call.id())));
        var plan = delegate.plan(call, observedContext, cancel);
        return new ToolCallPlan() {
            public boolean isConcurrencySafe() {
                var operation = ToolTelemetry.start(observedContext, IRuntimeTelemetry.Kind.TOOL_CLASSIFY,
                        ToolTelemetry.attributes(call.name(), call.id(), "classification"));
                return ToolTelemetry.sync(operation, plan::isConcurrencySafe, (span, safe) -> {
                    span.attribute("gode.tool.concurrency", safe ? "parallel" : "exclusive");
                    span.finish("success", null);
                });
            }
            public CompletionStage<Prepared> prepare() {
                var operation = ToolTelemetry.start(observedContext, IRuntimeTelemetry.Kind.TOOL_PREPARE,
                        ToolTelemetry.attributes(call.name(), call.id(), "prepare"));
                return ToolTelemetry.track(operation, plan::prepare, (span, prepared) ->
                        span.finish(prepared.isDispatchAllowed() ? "success" : "skipped", null))
                        .thenApply(prepared -> new Prepared() {
                    public boolean isDispatchAllowed() { return prepared.isDispatchAllowed(); }
                    public CompletionStage<ToolExecutionResult> dispatch() {
                        if (!prepared.isDispatchAllowed()) return prepared.dispatch();
                        var operation = telemetry.start(IRuntimeTelemetry.Kind.TOOL_BODY, parents.apply(call.id()),
                                Map.of("tool.name", call.name(), "tool.call.id", call.id()));
                        try {
                            return prepared.dispatch().whenComplete((result, failure) -> {
                                if (failure != null) operation.finish(TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error",
                                        TelemetryLlmCall.failureType(failure));
                                else finishTool(operation, result);
                            });
                        } catch (RuntimeException | Error failure) {
                            operation.finish("error", TelemetryLlmCall.failureType(failure));
                            throw failure;
                        }
                    }
                    public CompletionStage<ToolExecutionResult> complete(ToolExecutionResult result) {
                        var completion = ToolTelemetry.start(observedContext, IRuntimeTelemetry.Kind.TOOL_COMPLETE,
                                ToolTelemetry.attributes(call.name(), call.id(), "complete"));
                        return ToolTelemetry.result(completion, () -> prepared.complete(result));
                    }
                });
            }
        };
    }
    public static void finishTool(IRuntimeTelemetry.Operation operation, ToolExecutionResult result) {
        String code = result.errorCode();
        String outcome = !result.isError() ? "success"
                : code != null && (code.contains("ABORT") || code.contains("CANCEL")) ? "cancelled"
                : java.util.Set.of("TOOL_EXECUTION_DENIED", "TOOL_RESULT_BLOCKED", "TOOL_NOT_ALLOWED").contains(code == null ? "" : code) ? "blocked"
                : "TOOL_NOT_DISPATCHED".equals(code) ? "skipped" : "error";
        operation.finish(outcome, code);
    }
}
