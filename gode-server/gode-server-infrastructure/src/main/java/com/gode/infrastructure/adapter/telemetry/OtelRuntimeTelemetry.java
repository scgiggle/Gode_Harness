package com.gode.infrastructure.adapter.telemetry;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.model.valobj.llm.TokenUsage;
import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.LlmCallResult;
import com.gode.domain.agent.model.valobj.llm.StreamChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.gode.infrastructure.adapter.telemetry.modelcall.LocalModelCallRecords;
import com.gode.infrastructure.adapter.telemetry.modelcall.ModelCallCapture;
import io.opentelemetry.api.common.*;
import io.opentelemetry.api.metrics.*;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Context;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.export.PeriodicMetricReader;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;

/** OTel SDK 适配器；不安装全局 Provider，不使用线程本地父 Span，不上传会话正文。 */
public final class OtelRuntimeTelemetry implements IRuntimeTelemetry, AutoCloseable {
    private static final Set<String> TRACE_FIELDS = Set.of("session.id", "agent.id", "gode.turn", "gode.step",
            "gen_ai.provider.name", "gen_ai.request.model", "gen_ai.response.finish_reason", "gode.model.purpose",
            "gode.model.attempt", "tool.name", "tool.call.id", "gode.compaction.mode",
            "gode.context.estimated_input_tokens", "gode.context.tokens_before", "gode.context.tokens_after",
            "gode.context.phase", "gode.context.message_count", "gode.context.problem.action", "gode.context.problem.reason",
            "agent.role", "parent.session.id",
            "subagent.task.id", "parent.tool.call.id", "parent.trace.id", "gode.wait.kind",
            "gode.tool.phase", "gode.tool.interceptor", "gode.tool.listener", "gode.tool.index",
            "gode.tool.wait.reason", "gode.tool.max_parallel", "gode.tool.concurrency", "gode.tool.decision");
    private static final List<String> DIMENSIONS = List.of("gen_ai.provider.name", "gen_ai.request.model",
            "gode.model.purpose", "tool.name", "gode.compaction.mode", "agent.role", "gode.wait.kind",
            "gode.tool.phase", "gode.tool.wait.reason");
    private static final List<Double> BUCKETS = List.of(0.005, 0.01, 0.05, 0.1, 0.25, 0.5, 1d, 2.5, 5d, 10d, 30d, 60d, 120d, 300d);
    private final OpenTelemetrySdk sdk;
    private final Tracer tracer;
    private final LongCounter operations;
    private final LongUpDownCounter active;
    private final DoubleHistogram duration;
    private final DoubleHistogram firstOutput;
    private final DoubleHistogram firstText;
    private final LongHistogram contextTokensBefore;
    private final LongHistogram contextTokensAfter;
    private final LongCounter tokens;
    private final LongCounter usageReports;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final LocalModelCallRecords modelRecords;

    public static OtelRuntimeTelemetry create(OtelSettings settings) {
        return create(settings, null);
    }
    public static OtelRuntimeTelemetry create(OtelSettings settings, LocalModelCallRecords modelRecords) {
        Resource resource = Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), settings.serviceName(),
                AttributeKey.stringKey("service.version"), "1.0-SNAPSHOT"));
        var spanExporter = OtlpHttpSpanExporter.builder().setEndpoint(settings.tracesEndpoint())
                .setTimeout(Duration.ofSeconds(3)).build();
        var traces = SdkTracerProvider.builder().setResource(resource)
                .setSampler(Sampler.parentBased(Sampler.traceIdRatioBased(settings.sampleRatio())))
                .addSpanProcessor(BatchSpanProcessor.builder(spanExporter).setMaxQueueSize(2048)
                        .setMaxExportBatchSize(256).setScheduleDelay(Duration.ofSeconds(1))
                        .setExporterTimeout(Duration.ofSeconds(3)).build()).build();
        try {
            var metricExporter = OtlpHttpMetricExporter.builder().setEndpoint(settings.metricsEndpoint())
                    .setTimeout(Duration.ofSeconds(3)).build();
            var metrics = SdkMeterProvider.builder().setResource(resource).registerMetricReader(
                    PeriodicMetricReader.builder(metricExporter).setInterval(settings.metricInterval()).build()).build();
            try { return new OtelRuntimeTelemetry(OpenTelemetrySdk.builder().setTracerProvider(traces).setMeterProvider(metrics).build(), modelRecords); }
            catch (RuntimeException | Error failure) { metrics.close(); throw failure; }
        } catch (RuntimeException | Error failure) { traces.close(); throw failure; }
    }

    /** 也允许测试装配内存 Exporter/Reader；此实例接管 SDK 的关闭责任。 */
    public OtelRuntimeTelemetry(OpenTelemetrySdk sdk) {
        this(sdk, null);
    }
    /** modelRecords 是借用引用，由插件或测试调用方关闭。 */
    public OtelRuntimeTelemetry(OpenTelemetrySdk sdk, LocalModelCallRecords modelRecords) {
        this.sdk = Objects.requireNonNull(sdk);
        this.modelRecords = modelRecords;
        tracer = sdk.getTracer("com.gode.harness.runtime", "1.0");
        Meter meter = sdk.getMeter("com.gode.harness.runtime");
        operations = meter.counterBuilder("gode.runtime.operations").setDescription("Finished runtime operations").build();
        active = meter.upDownCounterBuilder("gode.runtime.active").setDescription("Currently running operations").build();
        duration = meter.histogramBuilder("gode.runtime.duration").setUnit("s").setExplicitBucketBoundariesAdvice(BUCKETS).build();
        firstOutput = meter.histogramBuilder("gode.model.first_output").setUnit("s").setExplicitBucketBoundariesAdvice(BUCKETS).build();
        firstText = meter.histogramBuilder("gode.runtime.first_text").setUnit("s").setExplicitBucketBoundariesAdvice(BUCKETS).build();
        var contextBuckets = List.of(0L, 128L, 512L, 1024L, 4096L, 8192L, 16384L, 32768L, 65536L, 131072L, 262144L, 1048576L);
        contextTokensBefore = meter.histogramBuilder("gode.context.tokens_before").ofLongs().setUnit("{token}")
                .setDescription("Estimated complete model input before committed compaction")
                .setExplicitBucketBoundariesAdvice(contextBuckets).build();
        contextTokensAfter = meter.histogramBuilder("gode.context.tokens_after").ofLongs().setUnit("{token}")
                .setDescription("Estimated complete model input after committed compaction")
                .setExplicitBucketBoundariesAdvice(contextBuckets).build();
        tokens = meter.counterBuilder("gode.model.tokens").setUnit("{token}").build();
        usageReports = meter.counterBuilder("gode.model.usage_reports").setDescription("Calls with or without reported usage").build();
    }

    public Operation start(Kind kind, Operation parent, Map<String, Object> attributes) {
        return start(kind, parent, attributes, List.of());
    }

    @Override public Operation start(Kind kind, Operation parent, Map<String, Object> attributes, List<TraceReference> links) {
        if (closed.get()) return NONE;
        Context parentContext = parent instanceof Observation observation ? observation.context : Context.root();
        var builder = tracer.spanBuilder(kind.spanName()).setParent(parentContext)
                .setSpanKind(kind == Kind.MODEL ? SpanKind.CLIENT : SpanKind.INTERNAL);
        for (var link : links) builder.addLink(SpanContext.createFromRemoteParent(link.traceId(), link.spanId(),
                link.sampled() ? TraceFlags.getSampled() : TraceFlags.getDefault(), TraceState.getDefault()));
        Span span = builder.startSpan();
        var observation = new Observation(kind, span, parentContext.with(span));
        String role = parent instanceof Observation p ? p.dimensions().get(AttributeKey.stringKey("agent.role")) : "root";
        observation.attribute("agent.role", role == null ? "root" : role);
        attributes.forEach(observation::attribute);
        observation.metricDimensions = observation.dimensions();
        active.add(1, observation.dimensions());
        return observation;
    }

    private final class Observation implements Operation {
        final Kind kind;
        final Span span;
        final Context context;
        final long started = System.nanoTime();
        final AtomicBoolean ended = new AtomicBoolean();
        final AtomicLong firstOutputNanos = new AtomicLong(-1);
        final AtomicLong firstTextNanos = new AtomicLong(-1);
        final Map<String, String> dimensions = new HashMap<>();
        volatile TokenUsage usage;
        volatile Long tokensBefore;
        volatile Long tokensAfter;
        volatile Attributes metricDimensions;
        private ModelCallCapture capture;
        private int modelAttempt = 1;
        private String modelPurpose = "chat";
        Observation(Kind kind, Span span, Context context) { this.kind = kind; this.span = span; this.context = context; }
        public Operation child(Kind kind, Map<String, Object> attributes) {
            if (ended.get()) return NONE;
            return OtelRuntimeTelemetry.this.start(kind, this, attributes);
        }
        public String traceId() { return span.getSpanContext().getTraceId(); }
        public TraceReference reference() {
            var value = span.getSpanContext();
            return value.isValid() ? new TraceReference(value.getTraceId(), value.getSpanId(), value.isSampled()) : null;
        }
        public synchronized void attribute(String name, Object value) {
            if (ended.get() || !TRACE_FIELDS.contains(name) || value == null) return;
            if (value instanceof Number number) {
                span.setAttribute(name, number.longValue());
                if (name.equals("gode.context.tokens_before")) tokensBefore = number.longValue();
                if (name.equals("gode.context.tokens_after")) tokensAfter = number.longValue();
                if (name.equals("gode.model.attempt")) modelAttempt = number.intValue();
            }
            else {
                String text = clean(value.toString());
                span.setAttribute(name, text);
                if (DIMENSIONS.contains(name)) dimensions.put(name, text);
                if (name.equals("gode.model.purpose")) modelPurpose = text;
            }
        }
        public synchronized void modelRequest(GenerateOptions request) {
            if (ended.get() || kind != Kind.MODEL || modelRecords == null || !modelRecords.enabled()) return;
            if (capture == null) {
                var identity = span.getSpanContext();
                capture = modelRecords.begin(identity.getTraceId(), identity.getSpanId(), identity.isSampled(),
                        dimensions.getOrDefault("agent.role", "root"), modelPurpose, modelAttempt, request);
            } else capture.normalized(request);
        }
        public synchronized void modelWireRequest(JsonNode body) { if (!ended.get() && capture != null) capture.wire(body); }
        public synchronized void modelChunk(StreamChunk chunk) { if (!ended.get() && capture != null) capture.chunk(chunk); }
        public synchronized void modelResult(LlmCallResult result) { if (!ended.get() && capture != null) capture.result(result); }
        private synchronized void finishModelRecord(String outcome, String errorType) {
            if (capture == null) return;
            try {
                var link = capture.finish(outcome, errorType == null ? null : safeErrorType(errorType), usage);
                span.setAttribute("gode.model.record.id", link.id());
                // 本地路径用于人工定位；不作为可公开访问的 URL，不在此处携带认证凭据。
                span.setAttribute("gode.model.record.file", link.file());
                span.setAttribute("gode.model.record.status", link.status());
                span.setAttribute("gode.model.record.truncated", link.truncated());
                span.setAttribute("gode.model.record.redacted", link.redacted());
                span.setAttribute("gode.model.record.input_format", link.inputFormat());
            } catch (RuntimeException ignored) {
                span.setAttribute("gode.model.record.status", "capture_error");
            } finally { capture = null; }
        }
        synchronized Attributes dimensions() {
            if (metricDimensions != null) return metricDimensions;
            var builder = Attributes.builder().put("gode.operation", kind.spanName());
            dimensions.forEach(builder::put);
            return builder.build();
        }
        public void firstOutput() {
            if (!ended.get() && firstOutputNanos.compareAndSet(-1, System.nanoTime() - started)) span.addEvent("model.first_output");
        }
        public void firstText() {
            if (!ended.get() && firstTextNanos.compareAndSet(-1, System.nanoTime() - started)) span.addEvent("response.first_text");
        }
        public void usage(TokenUsage usage) { if (!ended.get()) this.usage = usage; }
        public void finish(String outcome, String errorType) {
            if (!ended.compareAndSet(false, true)) return;
            try {
                String status = switch (outcome) {
                    case "completed", "success" -> "success";
                    case "cancelled", "aborted" -> "cancelled";
                    case "skipped", "compacted", "pruned", "recovered", "blocked", "max-tokens" -> outcome;
                    default -> "error";
                };
                span.setAttribute("gode.outcome", status);
                if (status.equals("error")) span.setStatus(StatusCode.ERROR);
                if (errorType != null) span.setAttribute("error.type", safeErrorType(errorType));
                if (kind == Kind.MODEL) finishModelRecord(status, errorType);
                var base = dimensions();
                var result = base.toBuilder().put("gode.outcome", status).build();
                operations.add(1, result);
                duration.record((System.nanoTime() - started) / 1_000_000_000d, result);
                Long before = tokensBefore, after = tokensAfter;
                if (kind == Kind.COMPACTION && Set.of("compacted", "pruned", "recovered").contains(status)
                        && before != null && after != null && before > 0 && after >= 0) {
                    contextTokensBefore.record(before, result);
                    contextTokensAfter.record(after, result);
                    span.setAttribute("gode.context.reduction_ratio", 1d - after.doubleValue() / before.doubleValue());
                }
                long text = firstTextNanos.get();
                if (text >= 0) {
                    firstText.record(text / 1_000_000_000d, result);
                    span.setAttribute("gode.response.first_text_seconds", text / 1_000_000_000d);
                }
                if (kind == Kind.MODEL) {
                    long first = firstOutputNanos.get();
                    if (first >= 0) {
                        firstOutput.record(first / 1_000_000_000d, result);
                        span.setAttribute("gode.model.first_output_seconds", first / 1_000_000_000d);
                    }
                    recordUsage(base);
                }
            } finally {
                try { active.add(-1, dimensions()); }
                finally { span.end(); }
            }
        }
        private void recordUsage(Attributes base) {
            TokenUsage value = usage;
            usageReports.add(1, base.toBuilder().put("gode.usage.reported", value != null).build());
            span.setAttribute("gode.usage.reported", value != null);
            if (value == null) return;
            token(base, "input_uncached", value.inputTokens());
            token(base, "output", value.outputTokens());
            token(base, "cache_read", value.cacheReadTokens());
            token(base, "cache_write", value.cacheWriteTokens());
            token(base, "reasoning", value.reasoningTokens());
            if (value.totalTokens() != null) span.setAttribute("gode.usage.total_tokens", value.totalTokens());
        }
        private void token(Attributes base, String type, Long count) {
            if (count == null) return;
            span.setAttribute("gode.usage." + type + "_tokens", count);
            tokens.add(count, base.toBuilder().put("gode.token.type", type).build());
        }
    }
    private static String clean(String value) { return value.replaceAll("[\\p{Cntrl}]", " ").substring(0, Math.min(value.length(), 128)); }
    private static String safeErrorType(String value) { return value.matches("[A-Za-z0-9_.-]{1,80}") ? value : "OTHER_ERROR"; }
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        var stopped = sdk.shutdown();
        stopped.join(5, TimeUnit.SECONDS);
        if (!stopped.isSuccess()) System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                "OTel shutdown did not finish successfully; some monitoring data may be lost");
    }
}
