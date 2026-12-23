package com.gode.domain.agent.service.runtime;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.service.runtime.agent.AgentDriver;
import com.gode.domain.agent.model.valobj.runtime.AgentInput;
import com.gode.domain.agent.service.runtime.context.problem.ProblemContextJournal;
import com.gode.domain.agent.service.runtime.agent.AgentListener;
import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.adapter.port.IToolRuntimePort;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.telemetry.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.gode.domain.agent.model.valobj.context.CompactionBudget;
import com.gode.domain.agent.model.valobj.context.CompactionResult;
import com.gode.domain.agent.model.valobj.context.OverflowRecoveryResult;
import com.gode.domain.agent.model.valobj.llm.LlmFailure;
import com.gode.domain.agent.model.valobj.llm.FinishReason;
import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.LlmCallResult;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.MessageSource;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.session.TurnEndReason;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.adapter.port.IContextCompaction;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.tool.schedule.ToolCallScheduler;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;

/**
 * 驱动一个会话中的模型调用和工具执行。
 *
 * 从会话日志构造模型请求，调度有界并行工具，并驱动多步骤循环。
 * 一个会话日志应只由一个 Loop 实例驱动。
 */
public final class ReactLoopAgent implements AgentDriver {

    private static final System.Logger LOG =
            System.getLogger(ReactLoopAgent.class.getName());

    /** 当前 Agent 的身份。 */
    private final String agentId;

    /** 当前会话所属用户。 */
    private final String userId;

    /** 当前 Loop 的配置。 */
    private final AgentOptions options;

    /** 当前会话的事件日志。 */
    private final SessionLog session;

    /** 模型运行接口。 */
    private final ILlmRuntimePort llm;

    /** 工具运行接口。 */
    private final IToolRuntimePort tools;

    /** 两者同时为 null 表示关闭自动压缩。 */
    private final IContextCompaction compaction;
    private final CompactionBudget compactionBudget;
    private final ModelContextRegistry modelContexts;
    private final IRuntimeTelemetry telemetry;
    private final com.gode.domain.agent.service.runtime.context.ContextTokenMeter problemContextMeter =
            new com.gode.domain.agent.service.runtime.context.ContextTokenMeter(
                    new com.gode.domain.agent.service.runtime.context.HeuristicTokenEstimator(
                            new com.fasterxml.jackson.databind.ObjectMapper()));

    /** 当前是否有一轮任务正在执行。 */
    private boolean running;
    private boolean acceptingInput;
    private final com.gode.domain.agent.service.runtime.session.SessionInbox inbox;

    /** 已分配的最大轮次编号，第一轮从 1 开始。 */
    private long turnCount;

    public ReactLoopAgent(
            String agentId,
            String userId,
            AgentOptions options,
            SessionLog session,
            ILlmRuntimePort llm,
            IToolRuntimePort tools
    ) {
        this(agentId, userId, options, session, llm, tools, null, null);
    }

    /** 可选接入请求前压缩，旧构造方式保持关闭。 */
    public ReactLoopAgent(
            String agentId,
            String userId,
            AgentOptions options,
            SessionLog session,
            ILlmRuntimePort llm,
            IToolRuntimePort tools,
            IContextCompaction compaction,
            CompactionBudget compactionBudget
    ) {
        this(agentId, userId, options, session, llm, tools, compaction, compactionBudget, new ModelContextRegistry());
    }

    public ReactLoopAgent(String agentId, String userId, AgentOptions options,
            SessionLog session, ILlmRuntimePort llm, IToolRuntimePort tools,
            IContextCompaction compaction, CompactionBudget compactionBudget, ModelContextRegistry modelContexts) {
        this(agentId, userId, options, session, llm, tools, compaction, compactionBudget, modelContexts, IRuntimeTelemetry.NOOP);
    }

    public ReactLoopAgent(String agentId, String userId, AgentOptions options,
            SessionLog session, ILlmRuntimePort llm, IToolRuntimePort tools,
            IContextCompaction compaction, CompactionBudget compactionBudget, ModelContextRegistry modelContexts,
            IRuntimeTelemetry telemetry) {
        this.telemetry = SafeRuntimeTelemetry.wrap(Objects.requireNonNull(telemetry));
        requireText(agentId, "agentId");
        requireText(userId, "userId");

        this.agentId = agentId;
        this.userId = userId;
        this.options = Objects.requireNonNull(options, "options");
        this.session = Objects.requireNonNull(session, "session");
        this.inbox = new com.gode.domain.agent.service.runtime.session.SessionInbox(session);
        this.llm = Objects.requireNonNull(llm, "llm");
        this.tools = Objects.requireNonNull(tools, "tools");

        if ((compaction == null) != (compactionBudget == null)) {
            throw new IllegalArgumentException(
                    "Compaction coordinator and budget must be provided together"
            );
        }
        if (compactionBudget != null && (options.maxTokens() == null
                || compactionBudget.reservedOutputTokens() < options.maxTokens())) {
            throw new IllegalArgumentException(
                    "Automatic compaction requires an explicit model output limit "
                            + "covered by the output reservation"
            );
        }
        this.compaction = compaction;
        this.compactionBudget = compactionBudget;
        this.modelContexts = Objects.requireNonNull(modelContexts, "modelContexts");

        // 仅恢复编号，不代表已经实现未结束轮次的中断恢复。
        for (SessionEvent event : session.events()) {
            if (event.data() instanceof SessionEventData.TurnStart start) {
                turnCount = Math.max(turnCount, start.turn());
            }
        }
    }

    /**
     * 执行一轮任务，包含一次或多次模型请求及工具执行。
     *
     * 当前方法会阻塞等待任务结束。
     * 返回结束原因；助手内容保存在会话日志中。
     */
    public TurnEndReason runTurn(
            Message.User input,
            CancellationToken cancellation
    ) {
        return runTurn(input, cancellation, AgentListener.NONE);
    }

    /** 实时通知只属于本轮，不会串入其他会话或摘要请求。 */
    public TurnEndReason runTurn(
            Message.User input, CancellationToken cancellation, AgentListener listener
    ) {
        return runTurn(input, cancellation, listener, com.gode.domain.agent.model.valobj.runtime.AgentRunObservation.ROOT);
    }

    @Override public TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener,
            com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
        return runTurn(new AgentInput(input), cancellation, listener, observation);
    }

    @Override public TurnEndReason runTurn(AgentInput submitted, CancellationToken cancellation, AgentListener listener,
            com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
        Message.User input = Objects.requireNonNull(submitted).message();
        Objects.requireNonNull(observation, "observation");
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(cancellation, "cancellation");
        Objects.requireNonNull(listener, "listener");

        // 已取消的请求不启动新轮次。
        cancellation.throwIfCancelled();

        // 如果本次启动被拒绝，不能关闭已有轮次，因此放在 try 外面。
        long turn = beginTurn(submitted);
        var attributes = new java.util.HashMap<String, Object>(Objects.requireNonNull(observation).attributes());
        attributes.putAll(Map.of("session.id", session.sessionId(), "agent.id", agentId, "gode.turn", turn));
        var turnTrace = telemetry.start(IRuntimeTelemetry.Kind.TURN, IRuntimeTelemetry.NONE, attributes, observation.links());
        if (!turnTrace.traceId().isEmpty()) LOG.log(System.Logger.Level.INFO,
                "Agent turn session={0} turn={1} traceId={2}", session.sessionId(), turn, turnTrace.traceId());

        TurnEndReason reason = new TurnEndReason.Error(
                "TURN_INCOMPLETE",
                "Turn did not complete"
        );
        try {
            listener.onUser(turn, input);
            AgentListener observedListener = new AgentListener() {
                public void onUser(long t, Message.User message) { listener.onUser(t, message); }
                public void onChunk(long t, long s, com.gode.domain.agent.model.valobj.llm.StreamChunk chunk) {
                    if (chunk instanceof com.gode.domain.agent.model.valobj.llm.StreamChunk.TextDelta text && !text.text().isEmpty())
                        turnTrace.firstText();
                    listener.onChunk(t, s, chunk);
                }
                public void onAssistant(long t, long s, Message.Assistant message) { listener.onAssistant(t, s, message); }
                public void onToolStarted(long t, long s, ToolCallBlock call) { listener.onToolStarted(t, s, call); }
                public void onToolResult(long t, long s, ToolCallBlock call, ToolExecutionResult result) { listener.onToolResult(t, s, call, result); }
                public void onUsageRecorded() { listener.onUsageRecorded(); }
            };
            reason = runSteps(turn, cancellation, observedListener, turnTrace);

        } catch (RuntimeException failure) {
            Throwable cause = failure;

            // join() 可能把真正的异常包装在 CompletionException 中。
            while (cause instanceof CompletionException
                    && cause.getCause() != null) {
                cause = cause.getCause();
            }

            if (cause instanceof CancellationException) {
                reason = new TurnEndReason.Aborted(
                        TurnEndReason.CancelCause.PARENT,
                        "Turn was cancelled by the caller"
                );
            } else {
                String message = cause.getMessage();

                reason = new TurnEndReason.Error(
                        "LOOP_ERROR",
                        message != null
                                ? message
                                : cause.getClass().getSimpleName()
                );
            }

        } finally {
            try {
                endTurn(turn, reason);
            } catch (RuntimeException | Error failure) {
                turnTrace.finish("error", TelemetryLlmCall.failureType(failure));
                throw failure;
            } finally {
                String outcome = reason instanceof TurnEndReason.Aborted ? "cancelled" : reason.kind();
                turnTrace.finish(outcome, reason instanceof TurnEndReason.Error error ? error.code() : null);
            }
        }

        return reason;
    }

    /** 执行本轮任务中的多个步骤。 */
    private TurnEndReason runSteps(
            long turn,
            CancellationToken cancellation,
            AgentListener listener,
            IRuntimeTelemetry.Operation turnTrace
    ) {
        for (long step = 1; step <= options.maxSteps(); step++) {
            cancellation.throwIfCancelled();

            // 只在完整工具组结束后的下一步骤入口领取，不插入尚未配对的调用和结果之间。
            for (Message.User message : claimInput(cancellation)) listener.onUser(turn, message);

            session.append(
                    new SessionEventData.StepStart(turn, step)
            );
            var stepTrace = telemetry.start(IRuntimeTelemetry.Kind.STEP, turnTrace,
                    Map.of("gode.turn", turn, "gode.step", step));

            try {
                // 1. 根据当前日志请求模型。
                LlmCallResult result = callModel(turn, step, cancellation, listener, stepTrace);
                String stepOutcome = result.finish() instanceof FinishReason.Error ? "error"
                        : result.finish() instanceof FinishReason.Aborted ? "cancelled"
                        : result.finish() instanceof FinishReason.MaxTokens ? "max-tokens" : "success";
                stepTrace.attribute("gen_ai.response.finish_reason", result.finish().kind());

                // 2. 提取本次模型提出的工具调用。
                List<ToolCallBlock> calls = result.content().stream()
                        .filter(block -> block instanceof ToolCallBlock)
                        .map(block -> (ToolCallBlock) block)
                        .toList();

                // 同一步骤中的调用 ID 必须唯一，否则结果无法明确关联。
                Set<String> callIds = new HashSet<>();
                for (ToolCallBlock call : calls) {
                    if (!callIds.add(call.id())) {
                        throw new IllegalStateException(
                                "Duplicate tool call ID: " + call.id()
                        );
                    }
                }

                // 3. 记录完整助手消息，包括其中的工具调用。
                Message.Assistant assistant = new Message.Assistant(
                        UUID.randomUUID().toString(),
                        result.content(),
                        new MessageSource.Model(
                                options.provider(),
                                options.model()
                        )
                );

                boolean interrupted =
                        result.finish() instanceof FinishReason.Aborted
                        || result.finish() instanceof FinishReason.Error;

                session.append(
                        new SessionEventData.AssistantMessage(
                                turn, step, assistant, interrupted
                        )
                );
                listener.onAssistant(turn, step, assistant);

                // 4. 订阅者在取消、错误、输出上限时不保留可执行工具调用。
                if (result.finish() instanceof FinishReason.Aborted
                        || result.finish() instanceof FinishReason.Error
                        || result.finish() instanceof FinishReason.MaxTokens) {
                    stepTrace.finish(stepOutcome, result.finish() instanceof FinishReason.Error error ? error.failure().code() : null);
                    return resolveTurnEndReason(result.finish());
                }

                // 5. 没有工具调用时结束；虚报工具调用的情况转换为错误。
                if (calls.isEmpty()) {
                    if (result.finish() instanceof FinishReason.Stop
                            && modelContexts.continueBeforeFinish(session,
                            new ToolExecutionContext(agentId, userId, session.sessionId(), turn, step), cancellation)) continue;
                    if (result.finish() instanceof FinishReason.Stop && continueForInput()) continue;
                    if (result.finish() instanceof FinishReason.ToolCalls) stepTrace.finish("error", "EMPTY_TOOL_CALLS");
                    return resolveTurnEndReason(result.finish());
                }

                // 6. 执行本步骤的工具，将每次调用的结果写入日志。
                boolean concludesTurn = executeToolCalls(
                        calls, turn, step, cancellation, listener, stepTrace
                );

                // 已提交的结果保留；取消后不再请求下一步模型。
                cancellation.throwIfCancelled();

                // 7. 工具明确要求结束本轮，不再调用模型。
                if (concludesTurn) {
                    if (modelContexts.continueBeforeFinish(session,
                            new ToolExecutionContext(agentId, userId, session.sessionId(), turn, step), cancellation)) continue;
                    if (continueForInput()) continue;
                    return new TurnEndReason.Completed();
                }

                // 下一步构造请求时，会从日志中读到本步工具结果。
            } catch (RuntimeException | Error failure) {
                stepTrace.finish(TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error",
                        TelemetryLlmCall.failureType(failure));
                throw failure;
            } finally {
                try { session.append(new SessionEventData.StepEnd(turn, step)); }
                catch (RuntimeException | Error failure) {
                    stepTrace.finish("error", TelemetryLlmCall.failureType(failure)); throw failure;
                } finally { stepTrace.finish("success", null); }
            }
        }

        return new TurnEndReason.Error(
                "MAX_STEPS_REACHED",
                "Maximum step count reached: " + options.maxSteps()
        );
    }

    /** 根据当前日志、Loop 配置和可用工具，构造一次模型请求。 */
    private GenerateOptions buildRequest(List<ToolSchema> schemas) {
        return new GenerateOptions(
                options.provider(),
                options.model(),
                options.reasoningEffort(),
                session.deriveMessages(),
                schemas,
                options.temperature(),
                options.maxTokens(),
                options.stop(),
                session.sessionId()
        );
    }

    /** 执行一次模型调用，等待流式结果收集完成。 */
    private LlmCallResult callModel(
            long turn,
            long step,
            CancellationToken cancellation,
            AgentListener listener,
            IRuntimeTelemetry.Operation stepTrace
    ) {
        cancellation.throwIfCancelled();

        ToolExecutionContext context = new ToolExecutionContext(
                agentId, userId, session.sessionId(), turn, step
        );
        List<ToolSchema> schemas;
        var contextTrace = telemetry.start(IRuntimeTelemetry.Kind.CONTEXT, stepTrace, Map.of("gode.context.phase", "before-compaction"));
        try {
            schemas = List.copyOf(tools.schemas(context));
            modelContexts.contribute(session, context, cancellation);
            observeProblemContext(contextTrace, cancellation);
            contextTrace.finish("success", null);
        } catch (RuntimeException | Error failure) {
            contextTrace.finish(TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error", TelemetryLlmCall.failureType(failure));
            throw failure;
        }
        compactBeforeRequest(schemas, cancellation, stepTrace);

        for (int attempt = 1; attempt <= 2; attempt++) {
            cancellation.throwIfCancelled();
            session.assertWritable();
            var requestTrace = telemetry.start(IRuntimeTelemetry.Kind.CONTEXT, stepTrace, Map.of("gode.context.phase", "request"));
            GenerateOptions request;
            try {
                // 压缩可能隐藏扩展目录，按日志可见历史重新确认，禁止仅在请求内临时拼接。
                modelContexts.contribute(session, context, cancellation);
                observeProblemContext(requestTrace, cancellation);
                checkProblemContextBudget(schemas);
                request = buildRequest(schemas);
                requestTrace.attribute("gode.context.message_count", request.messages().size());
                requestTrace.finish("success", null);
            } catch (RuntimeException | Error failure) {
                requestTrace.finish(TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error", TelemetryLlmCall.failureType(failure));
                throw failure;
            }
            // 恢复后重新派生可见历史；只重发模型请求，不重启步骤或重执行工具。
            LlmCallResult result;
            try {
                result = TelemetryLlmCall.collect(llm, request, cancellation,
                        chunk -> listener.onChunk(turn, step, chunk), telemetry, stepTrace, "chat", attempt)
                        .toCompletableFuture().join();
            } catch (RuntimeException failure) {
                session.append(new SessionEventData.ModelUsage(turn, step, attempt,
                        request.provider(), request.model(), null));
                listener.onUsageRecorded();
                throw failure;
            }
            // 先持久化，再通知页面。流内的 Usage 可能是累计快照，不能逐块相加。
            session.append(new SessionEventData.ModelUsage(turn, step, attempt,
                    request.provider(), request.model(), result.usage()));
            listener.onUsageRecorded();
            // 交给 runSteps 记录取消前的部分输出，不能在这里直接丢掉。
            if (result.finish() instanceof FinishReason.Aborted) {
                return result;
            }
            cancellation.throwIfCancelled();
            if (!(result.finish() instanceof FinishReason.Error error)) {
                return result;
            }
            session.append(new SessionEventData.ModelRequestError(
                    turn, step, attempt, error.failure()
            ));
            if (attempt == 2 || compaction == null || !result.content().isEmpty()
                    || !LlmFailure.CONTEXT_WINDOW_EXCEEDED.equals(error.failure().code())) {
                return result;
            }
            try {
                OverflowRecoveryResult recovery = recoverOverflowObserved(schemas, cancellation, stepTrace);
                cancellation.throwIfCancelled();
                session.append(new SessionEventData.ContextOverflowRecovery(turn, step, recovery));
                if (!recovery.canRetry()) {
                    return result;
                }
            } catch (RuntimeException failure) {
                cancellation.throwIfCancelled();
                session.assertWritable();
                Throwable cause = failure;
                while (cause instanceof CompletionException && cause.getCause() != null) {
                    cause = cause.getCause();
                }
                if (cause instanceof CancellationException cancelled) {
                    throw cancelled;
                }
                LOG.log(System.Logger.Level.WARNING,
                        "Context overflow recovery failed; preserving the model request error");
                return result;
            }
        }
        throw new IllegalStateException("Model request attempt limit exceeded");
    }

    /**
     * 与原版自动 pre-step 策略一致：普通压缩失败警告后继续，取消则中止。
     * 当前直接接入模型请求前，不代表已经实现通用 pre-step 插件机制。
     */
    private void compactBeforeRequest(
            List<ToolSchema> schemas,
            CancellationToken cancellation,
            IRuntimeTelemetry.Operation parent
    ) {
        if (compaction == null) {
            return;
        }

        var operation = telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, parent, Map.of("gode.compaction.mode", "automatic"));
        try {
            var result = compaction.compactIfNeeded(
                    session, schemas, compactionBudget, cancellation, telemetry, operation
            ).toCompletableFuture().join();
            String outcome = result instanceof CompactionResult.Compacted ? "compacted"
                    : result instanceof CompactionResult.Pruned ? "pruned" : "skipped";
            operation.attribute("gode.context.estimated_input_tokens", result.measurement().totalTokens());
            operation.finish(outcome, null);
        } catch (RuntimeException failure) {
            operation.finish(TelemetryLlmCall.isCancellation(failure) || cancellation.isCancelled() ? "cancelled" : "error",
                    TelemetryLlmCall.failureType(failure));
            cancellation.throwIfCancelled();
            session.assertWritable();
            Throwable cause = failure;
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof CancellationException cancelled) {
                throw cancelled;
            }
            // 不输出原始错误或请求，避免在警告中泄漏模型服务认证信息。
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Automatic context compaction failed; continuing the model request"
            );
        } catch (Error fatal) {
            operation.finish("error", TelemetryLlmCall.failureType(fatal));
            throw fatal;
        }
    }

    private OverflowRecoveryResult recoverOverflowObserved(List<ToolSchema> schemas, CancellationToken cancellation,
            IRuntimeTelemetry.Operation parent) {
        var operation = telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, parent,
                Map.of("gode.compaction.mode", "overflow-recovery"));
        try {
            var result = compaction.recoverOverflow(session, schemas, cancellation, telemetry, operation).toCompletableFuture().join();
            operation.attribute("gode.context.tokens_before", result.tokensBefore());
            operation.attribute("gode.context.tokens_after", result.tokensAfter());
            operation.finish(result.failureCode() != null ? "error" : result.canRetry() ? "recovered" : "skipped", result.failureCode());
            return result;
        } catch (RuntimeException | Error failure) {
            operation.finish(TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error", TelemetryLlmCall.failureType(failure));
            throw failure;
        }
    }

    /** 调度本步骤工具。执行体可并行，策略、日志和附加上下文保持模型顺序。 */
    private boolean executeToolCalls(List<ToolCallBlock> calls, long turn, long step,
            CancellationToken cancellation, AgentListener listener, IRuntimeTelemetry.Operation parent) {
        ToolExecutionContext context = new ToolExecutionContext(
                agentId, userId, session.sessionId(), turn, step, parent);
        Map<String, IRuntimeTelemetry.Operation> operations = new ConcurrentHashMap<>();
        var observedTools = new TelemetryToolRuntime(tools, telemetry, id -> operations.getOrDefault(id, parent));
        ToolCallScheduler.Batch batch;
        try {
            batch = new ToolCallScheduler(observedTools, options.maxParallelToolCalls())
                    .execute(calls, context, cancellation, new ToolCallScheduler.Events() {
                        public IRuntimeTelemetry.Operation observation(ToolCallBlock call) {
                            return operations.getOrDefault(call.id(), parent);
                        }
                        public void onCall(ToolCallBlock call) {
                            operations.put(call.id(), telemetry.start(IRuntimeTelemetry.Kind.TOOL, parent,
                                    Map.of("tool.name", call.name(), "tool.call.id", call.id())));
                            session.append(new SessionEventData.ToolCall(turn, step, call));
                        }
                        public void onStarted(ToolCallBlock call) {
                            listener.onToolStarted(turn, step, call);
                        }
                        public void onResult(ToolCallBlock call, ToolExecutionResult result) {
                            var operation = operations.getOrDefault(call.id(), IRuntimeTelemetry.NONE);
                            try {
                                session.append(new SessionEventData.ToolResult(turn, step, toToolResultMessage(call, result)));
                                listener.onToolResult(turn, step, call, result);
                                TelemetryToolRuntime.finishTool(operation, result);
                            } catch (RuntimeException | Error failure) {
                                operation.finish("error", TelemetryLlmCall.failureType(failure));
                                throw failure;
                            }
                        }
                    });
        } finally {
            // 持久化或调度失败也必须关闭已创建的观察操作；不会触发工具重试。
            operations.values().forEach(operation -> operation.finish("error", "TOOL_INCOMPLETE"));
        }
        boolean concludesTurn = false;
        // 不把用户角色上下文插进一组工具结果中间，也不按异步完成顺序拼接。
        for (ToolExecutionResult result : batch.results()) {
            for (Message.User extra : result.additionalContexts())
                session.append(new SessionEventData.UserMessage(extra));
            concludesTurn |= result.concludesTurn();
        }
        batch.throwIfFailed();
        return concludesTurn;
    }

    /** 将工具运行结果转换为可以加入模型历史的工具消息。 */
    private Message.ToolResult toToolResultMessage(
            ToolCallBlock call,
            ToolExecutionResult result
    ) {
        Objects.requireNonNull(call, "call");
        Objects.requireNonNull(result, "result");

        return new Message.ToolResult(
                UUID.randomUUID().toString(),
                result.content(),
                new MessageSource.Tool(call.name()),
                call.id(),
                result.isError()
        );
    }

    /** 将模型生成的结束原因，转换为本轮任务的结束原因。 */
    private TurnEndReason resolveTurnEndReason(FinishReason finish) {
        if (finish instanceof FinishReason.Stop) {
            return new TurnEndReason.Completed();
        }

        if (finish instanceof FinishReason.MaxTokens) {
            return new TurnEndReason.MaxTokens();
        }

        if (finish instanceof FinishReason.Aborted aborted) {
            return new TurnEndReason.Aborted(
                    TurnEndReason.CancelCause.PARENT,
                    aborted.failure().message()
            );
        }

        if (finish instanceof FinishReason.Error error) {
            return new TurnEndReason.Error(
                    error.failure().code(),
                    error.failure().message()
            );
        }

        return new TurnEndReason.Error(
                "EMPTY_TOOL_CALLS",
                "Model reported tool calls but returned no tool call blocks"
        );
    }

    /** 开始一轮任务，返回本轮编号。 */
    private synchronized long beginTurn(AgentInput input) {
        Objects.requireNonNull(input, "input");

        if (running) {
            throw new IllegalStateException(
                    "This Loop already has a running turn"
            );
        }

        long turn = Math.incrementExact(turnCount);

        synchronized (session) {
            var batch = new ArrayList<SessionLog.AppendRequest>();
            batch.add(new SessionLog.AppendRequest(new SessionEventData.TurnStart(turn), null));
            batch.addAll(ProblemContextJournal.inputs(session, List.of(input)));
            session.appendBatch(batch);
        }

        turnCount = turn;
        running = true;
        acceptingInput = true;

        return turn;
    }

    /** 记录一轮任务的结束，并释放运行状态。 */
    private synchronized void endTurn(long turn, TurnEndReason reason) {
        Objects.requireNonNull(reason, "reason");

        if (!running || turn != turnCount) {
            throw new IllegalStateException(
                    "Cannot end a turn that is not currently running"
            );
        }

        acceptingInput = false;
        inbox.clear();
        session.append(
                new SessionEventData.TurnEnd(turn, reason)
        );

        running = false;
    }

    @Override public synchronized void steer(Message.User input) {
        steer(new AgentInput(input));
    }

    @Override public synchronized void steer(AgentInput input) {
        if (!running || !acceptingInput) throw new IllegalStateException("本轮已进入收尾，请作为新消息发送");
        inbox.append(input);
    }

    private void observeProblemContext(IRuntimeTelemetry.Operation observation, CancellationToken cancellation) {
        var decision = ProblemContextJournal.ensureVisible(session, cancellation);
        observation.attribute("gode.context.problem.action", decision.action());
        observation.attribute("gode.context.problem.reason", decision.reason());
    }

    private void checkProblemContextBudget(List<ToolSchema> schemas) {
        if (compactionBudget == null) return;
        var events = session.events();
        SessionEventData.ProblemContextSelected selected = null;
        for (int i = events.size() - 1; i >= 0; i--)
            if (events.get(i).data() instanceof SessionEventData.ProblemContextSelected value) { selected = value; break; }
        if (selected == null || selected.problemHash() == null) return;
        long total = problemContextMeter.measure(session, schemas).totalTokens();
        if (total > compactionBudget.contextWindow() - compactionBudget.reservedOutputTokens() - compactionBudget.headroomTokens())
            throw new IllegalArgumentException("当前题目、代码与保留上下文超过模型输入预算，请缩短代码或减少附带内容");
    }

    private synchronized List<Message.User> claimInput(CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        return inbox.claim();
    }

    /** 与入箱共用锁，防止正常结束检查之后仍接收无人处理的消息。 */
    private synchronized boolean continueForInput() {
        if (inbox.hasPending()) return true;
        acceptingInput = false;
        return false;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);

        if (value.isBlank()) {
            throw new IllegalArgumentException(
                    name + " must not be blank"
            );
        }
    }
}
