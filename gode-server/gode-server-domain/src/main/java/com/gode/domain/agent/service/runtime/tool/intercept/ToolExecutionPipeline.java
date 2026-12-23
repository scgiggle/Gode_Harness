package com.gode.domain.agent.service.runtime.tool.intercept;

import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.model.valobj.tool.intercept.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.agent.adapter.port.ToolCallPlan;
import com.gode.domain.agent.adapter.port.IToolApprovalPort;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.telemetry.ToolTelemetry;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 通用执行策略流水线，不包含笔记、错题或界面业务。一次调用只派发一次工具。 */
public final class ToolExecutionPipeline {
    private static final System.Logger LOG = System.getLogger(ToolExecutionPipeline.class.getName());
    private final ToolInterceptorRegistry registry;
    private final IToolApprovalPort approvals;

    public ToolExecutionPipeline(ToolInterceptorRegistry registry) {
        this(registry, IToolApprovalPort.UNAVAILABLE);
    }

    public ToolExecutionPipeline(ToolInterceptorRegistry registry, IToolApprovalPort approvals) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.approvals = Objects.requireNonNull(approvals, "approvals");
    }

    public CompletionStage<ToolExecutionResult> execute(ToolInvocation invocation, RuntimeTool tool,
            BooleanSupplier stillAvailable) {
        return prepare(invocation, tool, stillAvailable).thenCompose(ToolCallPlan.Prepared::execute);
    }

    public CompletionStage<ToolCallPlan.Prepared> prepare(ToolInvocation invocation, RuntimeTool tool,
            BooleanSupplier stillAvailable) {
        return new Operation(invocation, tool, stillAvailable, registry.all(), approvals).prepare();
    }

    private static final class Operation {
        private final ToolInvocation invocation;
        private final RuntimeTool tool;
        private final BooleanSupplier stillAvailable;
        private final List<ToolExecutionInterceptor> hooks;
        private final IToolApprovalPort approvals;
        private volatile boolean bodyInvoked;
        private final AtomicBoolean dispatched = new AtomicBoolean();
        private final AtomicBoolean completed = new AtomicBoolean();

        Operation(ToolInvocation invocation, RuntimeTool tool, BooleanSupplier stillAvailable,
                List<ToolExecutionInterceptor> hooks, IToolApprovalPort approvals) {
            this.invocation = Objects.requireNonNull(invocation, "invocation");
            this.tool = Objects.requireNonNull(tool, "tool");
            this.stillAvailable = Objects.requireNonNull(stillAvailable, "stillAvailable");
            this.hooks = hooks;
            this.approvals = approvals;
        }

        CompletionStage<ToolCallPlan.Prepared> prepare() {
            return before(0).handle((decision, failure) -> {
                if (failure != null) {
                    rethrowFatal(failure);
                    return completed(error("TOOL_PRE_INTERCEPTOR_FAILED", "执行前策略处理失败，未启动工具。"));
                }
                if (cancelled() || decision instanceof PreToolDecision.Cancel)
                    return completed(abortedBefore());
                if (decision instanceof PreToolDecision.Deny deny)
                    return completed(error("TOOL_EXECUTION_DENIED", deny.reason()));
                if (decision instanceof PreToolDecision.Ask ask)
                    return completed(error("TOOL_APPROVAL_UNAVAILABLE", "该操作需要审批，当前未接通审批服务，未执行工具。" + ask.reason()));
                try {
                    // 异步策略等待期间插件可能停用；重新检查原工具身份和可用性。
                    if (!stillAvailable.getAsBoolean())
                        return completed(error("TOOL_NOT_ALLOWED", "工具已停用或当前调用不再允许。"));
                    if (cancelled()) return completed(abortedBefore());
                } catch (RuntimeException unavailable) {
                    return completed(error("TOOL_PRE_INTERCEPTOR_FAILED", "执行前可用性检查失败，未启动工具。"));
                }
                return completed((ToolExecutionResult) null);
            }).thenCompose(stage -> stage).thenApply(early -> new ToolCallPlan.Prepared() {
                public boolean isDispatchAllowed() { return early == null; }
                public CompletionStage<ToolExecutionResult> dispatch() {
                    if (!dispatched.compareAndSet(false, true))
                        return CompletableFuture.failedFuture(new IllegalStateException("Tool already dispatched"));
                    if (early != null) return completed(early);
                    if (cancelled()) return completed(abortedBefore());
                    try {
                        if (!stillAvailable.getAsBoolean())
                            return completed(error("TOOL_NOT_ALLOWED", "工具已停用或被替换，未启动工具。"));
                        if (cancelled()) return completed(abortedBefore());
                        return dispatchBody();
                    } catch (RuntimeException failure) {
                        return completed(error(bodyInvoked ? "TOOL_OUTCOME_UNKNOWN" : "TOOL_PRE_INTERCEPTOR_FAILED",
                                "工具派发未能正常结算，请先核实，勿自动重试。"));
                    }
                }
                public CompletionStage<ToolExecutionResult> complete(ToolExecutionResult result) {
                    if (!completed.compareAndSet(false, true))
                        return CompletableFuture.failedFuture(new IllegalStateException("Tool already completed"));
                    return finish(result);
                }
            });
        }

        private CompletionStage<ToolExecutionResult> dispatchBody() {
                bodyInvoked = true;
                return ToolTimeoutPolicy.execute(tool.timeoutMs(invocation.arguments()), invocation.cancellation(), token ->
                        invoke(() -> tool.execute(invocation.call().id(), invocation.arguments(),
                        invocation.context(), token)).handle((result, toolFailure) -> {
                    if (toolFailure == null) return result;
                    rethrowFatal(toolFailure);
                    if (unwrap(toolFailure) instanceof CancellationException)
                        return error("TOOL_ABORTED", "工具执行已取消；已经发送的写入可能生效，请先核实，勿自动重试。");
                    return error("TOOL_OUTCOME_UNKNOWN", "执行结果无法确认，操作可能已经生效。请先核实，勿自动重试写入。");
                }));
        }

        private CompletionStage<ToolExecutionResult> finish(ToolExecutionResult raw) {
            return after(0, raw)
                    .thenApply(result -> {
                        // 不丢弃已启动的异步任务。等策略/工具结算后，才确认本轮取消状态。
                        if (!cancelled() || result.isError()) return result;
                        if (!bodyInvoked) return abortedBefore();
                        List<ContentBlock> content = new ArrayList<>();
                        content.add(new TextBlock("TOOL_ABORTED: 调用已取消；工具已返回以下结果，已发生的操作不会回滚，勿重复写入。"));
                        content.addAll(result.content());
                        return new ToolExecutionResult(content, true, "TOOL_ABORTED", result.additionalContexts(), false);
                    }).thenApply(ToolExecutionPipeline::withErrorIdentity)
                    .thenCompose(result -> retain(0, result));
        }

        private CompletionStage<PreToolDecision> before(int index) {
            if (cancelled()) return completed(PreToolDecision.cancel());
            if (index == hooks.size()) return completed(PreToolDecision.allow());
            var operation = interceptor(index, "before");
            return ToolTelemetry.track(operation, () -> invoke(() -> hooks.get(index).before(invocation)), (span, decision) -> {
                String kind = decision instanceof PreToolDecision.Allow ? "allow"
                        : decision instanceof PreToolDecision.Ask ? "ask"
                        : decision instanceof PreToolDecision.Deny ? "deny" : "cancel";
                span.attribute("gode.tool.decision", kind);
                span.finish(kind.equals("deny") ? "blocked" : kind.equals("cancel") ? "cancelled" : "success", null);
            }).thenCompose(decision -> {
                if (cancelled()) return completed(PreToolDecision.cancel());
                if (decision instanceof PreToolDecision.Ask ask) {
                    return invoke(() -> approvals.request(invocation, ask.reason())).thenCompose(outcome -> {
                        if (cancelled()) return completed(PreToolDecision.cancel());
                        return switch (outcome) {
                            case ALLOWED_ONCE -> before(index + 1);
                            case REJECTED -> completed(PreToolDecision.deny("用户拒绝了本次操作，未启动工具。"));
                            case CANCELLED -> completed(PreToolDecision.cancel());
                            case UNAVAILABLE -> completed(ask);
                        };
                    });
                }
                // 第一项拒绝/取消/审批要求终止前置链；后面的 allow 无法覆盖。
                return decision instanceof PreToolDecision.Allow ? before(index + 1) : completed(decision);
            });
        }

        private CompletionStage<ToolExecutionResult> after(int index, ToolExecutionResult result) {
            if (index == hooks.size()) return completed(result);
            var operation = interceptor(index, "after");
            return ToolTelemetry.track(operation, () -> invoke(() -> hooks.get(index).after(invocation, result)), (span, decision) -> {
                boolean blocked = decision instanceof PostToolDecision.Block;
                span.attribute("gode.tool.decision", blocked ? "block" : "accept");
                span.finish(blocked ? "blocked" : "success", null);
            })
                    .handle((decision, failure) -> {
                        if (failure != null) {
                            rethrowFatal(failure);
                            return completed(error("TOOL_OUTCOME_UNKNOWN".equals(result.errorCode())
                                            ? "TOOL_OUTCOME_UNKNOWN" : "TOOL_POST_INTERCEPTOR_FAILED",
                                    bodyInvoked ? "工具可能已经生效，但结果处理失败；请先核实，勿自动重试写入。"
                                            : "结果处理失败，工具未启动。"));
                        }
                        if (decision instanceof PostToolDecision.Block block) {
                            List<ContentBlock> content = new ArrayList<>();
                            String code = result.isError() ? result.errorCode() : "TOOL_RESULT_BLOCKED";
                            content.add(new TextBlock(code + ": 结果被后置策略拦截；这不会回滚已经发生的操作。"));
                            content.addAll(block.feedback());
                            return completed(new ToolExecutionResult(content, true, code,
                                    block.additionalContexts(), false));
                        }
                        PostToolDecision.Accept accept = (PostToolDecision.Accept) decision;
                        List<Message.User> contexts = new ArrayList<>(result.additionalContexts());
                        contexts.addAll(accept.additionalContexts());
                        ToolExecutionResult updated = new ToolExecutionResult(
                                accept.content() == null ? result.content() : accept.content(),
                                result.isError(), result.errorCode(), contexts, result.concludesTurn());
                        return after(index + 1, updated);
                    }).thenCompose(stage -> stage);
        }

        private boolean cancelled() { return invocation.cancellation().isCancelled(); }

        private CompletionStage<ToolExecutionResult> retain(int index, ToolExecutionResult result) {
            if (index == hooks.size()) return completed(result);
            var operation = interceptor(index, "retain");
            // 将正文有效性检查也纳入观察；原有保留失败回退语义不变。
            return ToolTelemetry.track(operation, () -> invoke(() -> hooks.get(index).retain(invocation, result))
                    .thenApply(content -> new ToolExecutionResult(content, result.isError(), result.errorCode(),
                            result.additionalContexts(), result.concludesTurn())),
                    (span, retained) -> span.finish("success", null)).handle((retained, failure) -> {
                if (failure != null) {
                    rethrowFatal(failure);
                    // 工具可能已完成写入；保存预览失败不能伪装成工具失败或诱发重试。
                    LOG.log(System.Logger.Level.WARNING, "工具结果保留策略失败，保留原始正文");
                    return result;
                }
                return retained;
            }).thenCompose(updated -> retain(index + 1, updated));
        }

        private IRuntimeTelemetry.Operation interceptor(int index, String phase) {
            return ToolTelemetry.start(invocation.context(), IRuntimeTelemetry.Kind.TOOL_INTERCEPTOR,
                    java.util.Map.of("tool.name", invocation.name(), "tool.call.id", invocation.call().id(),
                            "gode.tool.phase", phase, "gode.tool.index", index,
                            "gode.tool.interceptor", ToolTelemetry.componentName(hooks.get(index))));
        }
    }

    private static ToolExecutionResult abortedBefore() {
        return error("TOOL_ABORTED_BEFORE_DISPATCH", "调用已取消，未启动工具。");
    }

    private static ToolExecutionResult error(String code, String text) {
        return ToolExecutionResult.failure(code, code + ": " + text);
    }

    /** 日志现有格式只存正文与错误标记，保留前缀可在恢复界面时识别拦截/取消。 */
    private static ToolExecutionResult withErrorIdentity(ToolExecutionResult result) {
        if (!result.isError()) return result;
        if (!result.content().isEmpty() && result.content().get(0) instanceof TextBlock first
                && first.text().startsWith(result.errorCode() + ":")) return result;
        List<ContentBlock> content = new ArrayList<>();
        content.add(new TextBlock(result.errorCode() + ":"));
        content.addAll(result.content());
        return new ToolExecutionResult(content, true, result.errorCode(), result.additionalContexts(), false);
    }

    private static <T> CompletionStage<T> completed(T value) { return CompletableFuture.completedFuture(value); }

    private static <T> CompletionStage<T> invoke(Supplier<CompletionStage<T>> action) {
        try {
            return Objects.requireNonNull(action.get(), "Callback returned null stage")
                    .thenApply(result -> Objects.requireNonNull(result, "Callback returned null result"));
        } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
    }

    private static Throwable unwrap(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }

    private static void rethrowFatal(Throwable failure) {
        if (unwrap(failure) instanceof Error fatal) throw fatal;
    }
}
