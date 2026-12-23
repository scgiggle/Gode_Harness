package com.gode.domain.agent.service.runtime.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.adapter.port.IToolRuntimePort;
import com.gode.domain.agent.adapter.port.ToolCallPlan;
import com.gode.domain.agent.adapter.port.IToolApprovalPort;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolExecutionPipeline;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.telemetry.ToolTelemetry;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * 基础工具运行层。
 * 负责工具查找、权限检查、参数解析校验以及执行派发。
 */
public final class DefaultToolRuntime implements IToolRuntimePort {

    private static final System.Logger LOG =
            System.getLogger(DefaultToolRuntime.class.getName());

    private final InMemoryToolRegistry registry;

    private final ToolExecutionListenerRegistry listenerRegistry;

    private final ObjectReader argumentReader;
    private final ToolExecutionPipeline pipeline;

    /** 保留原有调用方式，使用独立的监听器注册表。 */
    public DefaultToolRuntime(
            InMemoryToolRegistry registry,
            ObjectMapper objectMapper
    ) {
        this(registry, objectMapper, new ToolExecutionListenerRegistry());
    }

    /** 注入监听器注册表，通知需要与插件管理器共享同一实例。 */
    public DefaultToolRuntime(
            InMemoryToolRegistry registry,
            ObjectMapper objectMapper,
            ToolExecutionListenerRegistry listenerRegistry
    ) {
        this(registry, objectMapper, listenerRegistry, new ToolInterceptorRegistry());
    }

    /** 插件管理器与运行层必须共享相同的监听器和拦截器注册表。 */
    public DefaultToolRuntime(InMemoryToolRegistry registry, ObjectMapper objectMapper,
            ToolExecutionListenerRegistry listenerRegistry, ToolInterceptorRegistry interceptors) {
        this(registry, objectMapper, listenerRegistry, interceptors, IToolApprovalPort.UNAVAILABLE);
    }

    public DefaultToolRuntime(InMemoryToolRegistry registry, ObjectMapper objectMapper,
            ToolExecutionListenerRegistry listenerRegistry, ToolInterceptorRegistry interceptors, IToolApprovalPort approvals) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.listenerRegistry = Objects.requireNonNull(
                listenerRegistry,
                "listenerRegistry"
        );
        Objects.requireNonNull(objectMapper, "objectMapper");
        pipeline = new ToolExecutionPipeline(interceptors, approvals);

        // 使用独立配置，不修改外部传进来的 ObjectMapper。
        argumentReader = objectMapper.copy()
                .reader()
                .with(
                        DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY
                );
    }

    /** 只向模型提供当前上下文允许使用的工具。 */
    @Override
    public List<ToolSchema> schemas(ToolExecutionContext context) {
        Objects.requireNonNull(context, "context");

        return registry.all().stream()
                .filter(tool -> tool.isAvailable(context))
                .map(RuntimeTool::schema)
                .toList();
    }

    @Override
    public CompletionStage<ToolExecutionResult> execute(ToolCallBlock call,
            ToolExecutionContext context, CancellationToken cancellation) {
        return plan(call, context, cancellation).prepare().thenCompose(ToolCallPlan.Prepared::execute);
    }

    /** 捕获本批调用的原工具，不允许后续注册的同名工具接替执行。 */
    @Override
    public ToolCallPlan plan(ToolCallBlock call, ToolExecutionContext context, CancellationToken cancellation) {
        Objects.requireNonNull(call, "call");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(cancellation, "cancellation");
        RuntimeTool tool = registry.lookup(call.name()).orElse(null);
        return new ToolCallPlan() {
            public boolean isConcurrencySafe() {
                try {
                    if (tool == null || cancellation.isCancelled() || !available()) return false;
                    JsonNode args = validatedArguments(call, tool, context, "classification");
                    return tool.isConcurrencySafe(args.deepCopy());
                } catch (RuntimeException invalid) { return false; }
            }

            private boolean available() {
                return registry.lookup(call.name()).orElse(null) == tool && tool.isAvailable(context);
            }

            public CompletionStage<Prepared> prepare() {
                try {
                    if (cancellation.isCancelled()) return ready("TOOL_ABORTED_BEFORE_DISPATCH", "Cancelled before tool dispatch");
                    if (tool == null) return ready("UNKNOWN_TOOL", "No registered tool named: " + call.name());
                    if (!available()) return ready("TOOL_NOT_ALLOWED", "Tool no longer registered or allowed");
                    JsonNode args;
                    try {
                        args = validatedArguments(call, tool, context, "prepare");
                    } catch (IllegalArgumentException invalid) {
                        return ready("INVALID_TOOL_ARGUMENTS", invalid.getMessage());
                    }
                    if (cancellation.isCancelled()) return ready("TOOL_ABORTED_BEFORE_DISPATCH", "Cancelled before tool dispatch");
                    if (!available()) return ready("TOOL_NOT_ALLOWED", "Tool access is no longer allowed");
                    List<ToolExecutionListener> listeners = listenerRegistry.all();
                    notifyListeners(listeners, call, context, "started", listener -> listener.onStarted(call, context));
                    return pipeline.prepare(new ToolInvocation(call, args, context, cancellation), tool, this::available)
                            .whenComplete((prepared, failure) -> {
                                if (failure != null) notifyListeners(listeners, call, context, "failed", listener -> listener.onFailed(call, context, failure));
                            }).thenApply(prepared -> new Prepared() {
                                public boolean isDispatchAllowed() { return prepared.isDispatchAllowed(); }
                                private volatile Throwable dispatchFailure;
                                public CompletionStage<ToolExecutionResult> dispatch() {
                                    try {
                                        return prepared.dispatch().whenComplete((raw, failure) -> dispatchFailure = failure);
                                    } catch (RuntimeException | Error failure) {
                                        dispatchFailure = failure;
                                        return CompletableFuture.failedFuture(failure);
                                    }
                                }
                                public CompletionStage<ToolExecutionResult> complete(ToolExecutionResult raw) {
                                    return prepared.complete(raw).whenComplete((result, failure) -> {
                                        Throwable problem = failure == null ? dispatchFailure : failure;
                                        if (problem == null) notifyListeners(listeners, call, context, "completed", listener -> listener.onCompleted(call, context, result));
                                        else notifyListeners(listeners, call, context, "failed", listener -> listener.onFailed(call, context, problem));
                                    });
                                }
                                @Override public CompletionStage<ToolExecutionResult> execute() {
                                    // 单次 execute 保留原有异常通知；批调度在有序 complete 时通知。
                                    return dispatch().handle((raw, failure) -> {
                                        if (failure == null) return complete(raw);
                                        notifyListeners(listeners, call, context, "failed", listener -> listener.onFailed(call, context, failure));
                                        return CompletableFuture.<ToolExecutionResult>failedFuture(failure);
                                    }).thenCompose(stage -> stage);
                                }
                            });
                } catch (RuntimeException failure) { return CompletableFuture.failedFuture(failure); }
            }
        };
    }

    private JsonNode validatedArguments(ToolCallBlock call, RuntimeTool tool, ToolExecutionContext context, String phase) {
        var operation = ToolTelemetry.start(context, IRuntimeTelemetry.Kind.TOOL_VALIDATE,
                ToolTelemetry.attributes(call.name(), call.id(), phase));
        return ToolTelemetry.sync(operation, () -> {
            JsonNode args = arguments(call);
            tool.validateArguments(args.deepCopy());
            return args;
        }, (span, args) -> span.finish("success", null));
    }

    private JsonNode arguments(ToolCallBlock call) {
        try {
            JsonNode args = argumentReader.readTree(call.arguments());
            if (args == null || !args.isObject()) throw new IllegalArgumentException("Tool arguments must be a JSON object");
            return args;
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Arguments must contain exactly one valid JSON object");
        }
    }

    private static CompletionStage<ToolCallPlan.Prepared> ready(String code, String message) {
        return CompletableFuture.completedFuture(new ToolCallPlan.Prepared() {
            public boolean isDispatchAllowed() { return false; }
            public CompletionStage<ToolExecutionResult> dispatch() { return failure(code, message); }
        });
    }

    /** 隔离普通监听异常，继续通知其他监听器；不吞掉 Error。 */
    private void notifyListeners(
            List<ToolExecutionListener> listeners,
            ToolCallBlock call,
            ToolExecutionContext context,
            String phase,
            Consumer<ToolExecutionListener> notification
    ) {
        for (int index = 0; index < listeners.size(); index++) {
            ToolExecutionListener listener = listeners.get(index);
            var operation = ToolTelemetry.start(context, IRuntimeTelemetry.Kind.TOOL_LISTENER,
                    java.util.Map.of("tool.name", call.name(), "tool.call.id", call.id(),
                            "gode.tool.phase", phase, "gode.tool.index", index,
                            "gode.tool.listener", ToolTelemetry.componentName(listener)));
            try {
                ToolTelemetry.sync(operation, () -> { notification.accept(listener); return null; },
                        (span, ignored) -> span.finish("success", null));
            } catch (RuntimeException failure) {
                // 不输出异常内容，避免日志泄露敏感参数。
                LOG.log(
                        System.Logger.Level.WARNING,
                        "工具执行监听器发生异常"
                );
            }
        }
    }

    /** 将可明确判断的失败包装为已经完成的异步结果。 */
    private static CompletionStage<ToolExecutionResult> failure(
            String code,
            String message
    ) {
        return CompletableFuture.completedFuture(
                ToolExecutionResult.failure(code, code + ": " + message)
        );
    }
}
