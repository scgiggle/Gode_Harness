package com.gode.domain.agent.service.runtime.subagent.structured;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.scope.AgentCapabilityScope;
import com.gode.domain.agent.service.runtime.session.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** 一次 activation 的结果协议。包住完整执行管线，在后置策略和取消判定之后提交。 */
public final class StructuredSubagentOutput {
    public static final String TOOL = "structured_output";
    private final SessionLog session;
    private final String taskId;
    private final StructuredOutputSchema schema;
    private final ObjectReader reader;
    private Object reservation;
    private JsonNode captured;

    public StructuredSubagentOutput(AgentCapabilityScope scope, SessionLog session, String taskId,
            StructuredOutputSchema schema, ObjectMapper json, BooleanSupplier canComplete) {
        this.session = session; this.taskId = taskId; this.schema = schema;
        reader = json.copy().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        var context = scope.context();
        var tool = new RuntimeTool() {
            public ToolSchema schema() { return new ToolSchema(TOOL,
                    "提交本次子任务的最终结构化结果，参数必须完全符合定义。只在完成所有工作后调用一次。", schema.json()); }
            public boolean isAvailable(ToolExecutionContext c) { return session.sessionId().equals(c.sessionId()); }
            public void validateArguments(JsonNode args) { schema.validate(args); }
            public CompletionStage<ToolExecutionResult> execute(String id, JsonNode args, ToolExecutionContext c, CancellationToken token) {
                token.throwIfCancelled(); schema.validate(args);
                if (!canComplete.getAsBoolean()) return done(ToolExecutionResult.failure("STRUCTURED_INPUT_PENDING",
                        "请先处理已接收的补充消息和子任务结果，再提交最终结果。"));
                return done(new ToolExecutionResult(List.of(new TextBlock("Structured output recorded.")), false, null, List.of(), true));
            }
        };
        context.register(tool);
        var prompted = new AtomicBoolean();
        context.beforeModel("subagent-structured-output", (log, execution, cancellation) -> {
            if (!log.sessionId().equals(session.sessionId()) || prompted.get()) return;
            log.append(new SessionEventData.SystemMessage(execution.turn(), execution.step(), new Message.System(
                    UUID.randomUUID().toString(), List.of(new TextBlock(
                            "本次子任务要求结构化结果。完成后必须调用 structured_output，参数严格符合该工具定义。"
                                    + "普通文字不算完成结果。先处理补充消息与子任务，再提交；成功提交后不要继续调用工具。")),
                    new MessageSource.SystemPrompt())));
            prompted.set(true);
        });
    }

    public synchronized JsonNode captured() { return captured == null ? null : captured.deepCopy(); }

    /** 与提交预留互斥：新输入不能在校验后、提交前悄悄被接收。 */
    public synchronized void acceptInput(Runnable action) {
        if (reservation != null || captured != null) throw new IllegalStateException("子 Agent 正在提交或已提交结构化结果，请等待本次任务结束");
        action.run();
    }

    public IToolRuntimePort wrap(IToolRuntimePort delegate) {
        return new IToolRuntimePort() {
            public List<ToolSchema> schemas(ToolExecutionContext c) { return delegate.schemas(c); }
            public CompletionStage<ToolExecutionResult> execute(ToolCallBlock call, ToolExecutionContext c, CancellationToken token) {
                return plan(call, c, token).prepare().thenCompose(ToolCallPlan.Prepared::execute);
            }
            public ToolCallPlan plan(ToolCallBlock call, ToolExecutionContext c, CancellationToken token) {
                var original = delegate.plan(call, c, token);
                boolean capture = call.name().equals(TOOL);
                return new ToolCallPlan() {
                    public boolean isConcurrencySafe() { return !capture && original.isConcurrencySafe(); }
                    public CompletionStage<Prepared> prepare() {
                        return original.prepare().thenApply(prepared -> new Prepared() {
                            public boolean isDispatchAllowed() { return prepared.isDispatchAllowed(); }
                            final Object operation = new Object();
                            final AtomicBoolean dispatched = new AtomicBoolean(), completed = new AtomicBoolean();
                            JsonNode staged;
                            public CompletionStage<ToolExecutionResult> dispatch() {
                                if (!dispatched.compareAndSet(false, true)) return CompletableFuture.failedFuture(new IllegalStateException("Tool already dispatched"));
                                synchronized (StructuredSubagentOutput.this) {
                                    // Recheck after ALL pre-interceptors, even for plans prepared before capture.
                                    if (captured != null || reservation != null) return done(ToolExecutionResult.failure(
                                            "STRUCTURED_OUTPUT_CLOSED", "结构化结果正在提交或已提交，未执行此工具。"));
                                    if (capture) reservation = operation;
                                }
                                try {
                                    return prepared.dispatch().thenApply(raw -> {
                                        if (capture && !raw.isError() && raw.concludesTurn()) {
                                            try { staged = reader.readTree(call.arguments()); }
                                            catch (java.io.IOException invalid) { throw new IllegalStateException("Invalid accepted structured arguments", invalid); }
                                            schema.validate(staged);
                                        }
                                        return raw;
                                    }).whenComplete((raw, failure) -> { if (failure != null) release(operation); });
                                } catch (RuntimeException | Error failure) { release(operation); throw failure; }
                            }
                            public CompletionStage<ToolExecutionResult> complete(ToolExecutionResult raw) {
                                if (!completed.compareAndSet(false, true)) return CompletableFuture.failedFuture(new IllegalStateException("Tool already completed"));
                                try {
                                    return prepared.complete(raw).thenApply(result -> {
                                        synchronized (StructuredSubagentOutput.this) {
                                            if (capture && reservation == operation && staged != null
                                                    && !result.isError() && result.concludesTurn() && !token.isCancelled()) {
                                                session.append(new SessionEventData.SubagentStructuredResult(taskId, staged));
                                                captured = staged.deepCopy();
                                            }
                                        }
                                        return result;
                                    }).whenComplete((result, failure) -> release(operation));
                                } catch (RuntimeException | Error failure) { release(operation); throw failure; }
                            }
                        });
                    }
                };
            }
        };
    }

    private synchronized void release(Object operation) { if (reservation == operation) reservation = null; }
    private static <T> CompletionStage<T> done(T value) { return CompletableFuture.completedFuture(value); }
}
