package com.gode.infrastructure.adapter.telemetry;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.context.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.ReactLoopAgent;
import com.gode.domain.agent.service.runtime.agent.AgentListener;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.*;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.tool.*;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.*;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class RuntimeTelemetryTest {
    final ObjectMapper json = new ObjectMapper();
    final AgentOptions options = new AgentOptions("fake-provider", "fake-model", null, null, 128, List.of(), 4, 2);
    static final String SECRET = "private-message-api-key-cookie";
    Message.User user(String text) { return new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(text)), new MessageSource.User()); }
    Flow.Publisher<StreamChunk> stream(List<StreamChunk> chunks) {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            boolean sent, cancelled;
            public void request(long n) {
                if (sent) return;
                sent = true;
                for (var chunk : chunks) if (!cancelled) subscriber.onNext(chunk);
                if (!cancelled) subscriber.onComplete();
            }
            public void cancel() { cancelled = true; }
        });
    }
    List<StreamChunk> answer(String text, TokenUsage usage) {
        var chunks = new ArrayList<StreamChunk>(List.of(new StreamChunk.BlockStart(0, "text"),
                new StreamChunk.TextDelta(0, text), new StreamChunk.BlockEnd(0, new TextBlock(text))));
        if (usage != null) chunks.add(new StreamChunk.Usage(usage));
        chunks.add(new StreamChunk.Finish(new FinishReason.Stop())); return chunks;
    }
    static String attr(SpanData span, String key) { return span.getAttributes().get(AttributeKey.stringKey(key)); }
    static class Fixture implements AutoCloseable {
        final InMemorySpanExporter spans = InMemorySpanExporter.create();
        final InMemoryMetricReader metrics = InMemoryMetricReader.create();
        final SdkTracerProvider traces = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
        final SdkMeterProvider meters = SdkMeterProvider.builder().registerMetricReader(metrics).build();
        final OtelRuntimeTelemetry telemetry = new OtelRuntimeTelemetry(OpenTelemetrySdk.builder().setTracerProvider(traces).setMeterProvider(meters).build());
        SpanData one(String name) { return spans.getFinishedSpanItems().stream().filter(s -> s.getName().equals(name)).findFirst().orElseThrow(); }
        List<SpanData> all(String name) { return spans.getFinishedSpanItems().stream().filter(s -> s.getName().equals(name)).toList(); }
        void balanced() {
            var active = metrics.collectAllMetrics().stream().filter(m -> m.getName().equals("gode.runtime.active")).findFirst().orElseThrow();
            assertTrue(active.getLongSumData().getPoints().stream().allMatch(p -> p.getValue() == 0));
        }
        public void close() { telemetry.close(); }
    }
    ReactLoopAgent loop(SessionLog log, ILlmRuntimePort model, IToolRuntimePort tools, Fixture fixture) {
        return new ReactLoopAgent("agent", "user", options, log, model, tools, null, null, new ModelContextRegistry(), fixture.telemetry);
    }

    @Test void problemContextDecisionsAreObservableWithoutExportingSnapshotContent() {
        try (var fixture = new Fixture()) {
            var log = new SessionLog("context-session");
            ILlmRuntimePort model = (request, token) -> stream(answer("OK", null));
            var loop = loop(log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json), fixture);
            var snapshot = new ProblemContextInput(new ProblemContextInput.Problem("two-sum", SECRET), true,
                    new ProblemContextInput.Code("java", SECRET));
            for (int i = 0; i < 2; i++) assertInstanceOf(TurnEndReason.Completed.class, loop.runTurn(
                    new com.gode.domain.agent.model.valobj.runtime.AgentInput(user("question"), snapshot), new CancellationSource().token(),
                    AgentListener.NONE, com.gode.domain.agent.model.valobj.runtime.AgentRunObservation.ROOT));
            var contexts = fixture.all("context.prepare");
            assertEquals(2, contexts.stream().filter(s -> "appended".equals(attr(s, "gode.context.problem.action"))).count());
            assertEquals(2, contexts.stream().filter(s -> "reused".equals(attr(s, "gode.context.problem.action"))).count());
            assertTrue(contexts.stream().anyMatch(s -> "unchanged".equals(attr(s, "gode.context.problem.reason"))));
            assertTrue(fixture.spans.getFinishedSpanItems().stream().noneMatch(s -> s.getAttributes().toString().contains(SECRET)));
            fixture.balanced();
        }
    }

    @Test void parallelToolBodiesKeepCorrectParentsAndUsageSnapshotsAreNotDoubleCounted() throws Exception {
        try (var fixture = new Fixture()) {
            var ready = new CountDownLatch(2);
            var first = new CompletableFuture<ToolExecutionResult>(); var second = new CompletableFuture<ToolExecutionResult>();
            var registry = new InMemoryToolRegistry();
            registry.register(new RuntimeTool() {
                public ToolSchema schema() { return new ToolSchema("read", "read", json.createObjectNode().put("type", "object")); }
                public boolean isAvailable(ToolExecutionContext context) { return true; }
                public boolean isConcurrencySafe(JsonNode args) { return true; }
                public void validateArguments(JsonNode args) {}
                public CompletionStage<ToolExecutionResult> execute(String id, JsonNode args, ToolExecutionContext ctx, CancellationToken token) {
                    ready.countDown(); return id.equals("A") ? first : second;
                }
            });
            var count = new AtomicInteger();
            ILlmRuntimePort model = (request, token) -> {
                if (count.incrementAndGet() > 1) return stream(answer("done " + SECRET, null));
                var chunks = new ArrayList<StreamChunk>();
                for (int i = 0; i < 2; i++) {
                    var call = new ToolCallBlock(i == 0 ? "A" : "B", "read", "{\"private\":\"" + SECRET + "\"}");
                    chunks.add(new StreamChunk.BlockStart(i, "tool-call"));
                    chunks.add(new StreamChunk.ToolCallDelta(i, call.id(), call.name(), call.arguments()));
                    chunks.add(new StreamChunk.BlockEnd(i, call));
                }
                chunks.add(new StreamChunk.Usage(new TokenUsage(1, 1)));
                chunks.add(new StreamChunk.Usage(new TokenUsage(10, 4, 17L, 3L, 0L, 2L)));
                chunks.add(new StreamChunk.Finish(new FinishReason.ToolCalls())); return stream(chunks);
            };
            var executor = Executors.newSingleThreadExecutor();
            try {
                var run = executor.submit(() -> loop(new SessionLog("parallel-session"), model, new DefaultToolRuntime(registry, json), fixture)
                        .runTurn(user(SECRET), new CancellationSource().token()));
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                second.complete(ToolExecutionResult.failure("READ_FAILED", SECRET));
                first.complete(ToolExecutionResult.success(List.of(new TextBlock(SECRET))));
                assertInstanceOf(TurnEndReason.Completed.class, run.get(5, TimeUnit.SECONDS));
            } finally { first.complete(ToolExecutionResult.success(List.of())); second.complete(ToolExecutionResult.success(List.of())); executor.shutdownNow(); }
            var turn = fixture.one("agent.turn");
            var spans = fixture.spans.getFinishedSpanItems();
            assertTrue(spans.stream().allMatch(s -> s.getTraceId().equals(turn.getTraceId())));
            assertEquals(2, fixture.all("model.request").size()); assertEquals(2, fixture.all("tool.invoke").size());
            var bodies = fixture.all("tool.dispatch"); assertEquals(2, bodies.size());
            assertTrue(bodies.get(0).getStartEpochNanos() < bodies.get(1).getEndEpochNanos()
                    && bodies.get(1).getStartEpochNanos() < bodies.get(0).getEndEpochNanos());
            for (var body : bodies) {
                var parent = spans.stream().filter(s -> s.getSpanId().equals(body.getParentSpanId())).findFirst().orElseThrow();
                assertEquals("tool.invoke", parent.getName()); assertEquals(attr(body, "tool.call.id"), attr(parent, "tool.call.id"));
            }
            assertTrue(bodies.stream().anyMatch(s -> s.getStatus().getStatusCode() == StatusCode.ERROR));
            assertFalse(spans.toString().contains(SECRET));
            var metric = fixture.metrics.collectAllMetrics().stream().filter(m -> m.getName().equals("gode.model.tokens")).findFirst().orElseThrow();
            long input = metric.getLongSumData().getPoints().stream()
                    .filter(p -> "input_uncached".equals(p.getAttributes().get(AttributeKey.stringKey("gode.token.type"))))
                    .mapToLong(p -> p.getValue()).sum();
            assertEquals(10, input); // second model returned no usage; first used its final snapshot
            assertEquals(2, fixture.all("model.request").stream().filter(s -> s.getAttributes()
                    .get(AttributeKey.doubleKey("gode.model.first_output_seconds")) != null).count());
            fixture.balanced();
        }
    }

    @Test void summaryModelRequestIsAChildOfCompactionAndContributesItsOwnUsage() {
        try (var fixture = new Fixture()) {
            var log = new SessionLog("summary-session");
            log.append(new SessionEventData.UserMessage(user("old long background ".repeat(1000))));
            log.append(new SessionEventData.AssistantMessage(1, 1,
                    new Message.Assistant("old-assistant", List.of(new TextBlock("old answer")), new MessageSource.Model("fake-provider", "fake-model")), false));
            var calls = new AtomicInteger();
            ILlmRuntimePort model = (request, token) -> stream(answer(calls.incrementAndGet() == 1 ? "User supplied background; await the next question." : "OK",
                    new TokenUsage(20, 5, 25L, 0L, 0L, 0L)));
            var estimator = new HeuristicTokenEstimator(json);
            var compaction = new CompactionCoordinator(estimator,
                    new LlmContextSummarizer(model, options.provider(), options.model(), 128, log.sessionId()), new ToolResultPruner());
            var loop = new ReactLoopAgent("agent", "user", options, log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json),
                    compaction, new CompactionBudget(2048, 128, 0, 0.5, 0), new ModelContextRegistry(), fixture.telemetry);
            assertInstanceOf(TurnEndReason.Completed.class, loop.runTurn(user("continue"), new CancellationSource().token()));
            assertEquals(2, calls.get());
            var summary = fixture.all("model.request").stream().filter(s -> "summary".equals(attr(s, "gode.model.purpose"))).findFirst().orElseThrow();
            assertEquals(fixture.one("context.compaction").getSpanId(), summary.getParentSpanId());
            assertEquals("compacted", attr(fixture.one("context.compaction"), "gode.outcome"));
            assertEquals(1, log.events().stream().filter(e -> e.data() instanceof SessionEventData.CompactionSummary).count());
            fixture.balanced();
        }
    }

    @Test void cancelClosesSpansOnceAndRetainsThePartialAssistantMessage() throws Exception {
        try (var fixture = new Fixture()) {
            var ready = new CountDownLatch(1); var cancelled = new AtomicInteger(); var source = new CancellationSource();
            ILlmRuntimePort model = (request, token) -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) { subscriber.onNext(new StreamChunk.BlockStart(0, "text"));
                    subscriber.onNext(new StreamChunk.TextDelta(0, "partial")); ready.countDown(); }
                public void cancel() { cancelled.incrementAndGet(); }
            });
            var log = new SessionLog("cancel-session"); var executor = Executors.newSingleThreadExecutor();
            try {
                var run = executor.submit(() -> loop(log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json), fixture).runTurn(user(SECRET), source.token()));
                assertTrue(ready.await(5, TimeUnit.SECONDS)); source.cancel();
                assertInstanceOf(TurnEndReason.Aborted.class, run.get(5, TimeUnit.SECONDS));
            } finally { source.cancel(); executor.shutdownNow(); }
            assertEquals(1, cancelled.get()); assertEquals(1, fixture.all("model.request").size());
            assertEquals("cancelled", attr(fixture.one("model.request"), "gode.outcome"));
            assertEquals("cancelled", attr(fixture.one("agent.turn"), "gode.outcome"));
            assertEquals(StatusCode.UNSET, fixture.one("model.request").getStatus().getStatusCode());
            assertTrue(log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.AssistantMessage a && a.interrupted()));
            fixture.balanced();
        }
    }

    @Test void modelFailureAndSeparateSessionsAreCorrelatedWithoutCopyingErrorBodies() {
        try (var fixture = new Fixture()) {
            var tools = new DefaultToolRuntime(new InMemoryToolRegistry(), json);
            ILlmRuntimePort failure = (request, token) -> stream(List.of(new StreamChunk.Finish(new FinishReason.Error(new LlmFailure("AUTH_ERROR", SECRET)))));
            assertInstanceOf(TurnEndReason.Error.class, loop(new SessionLog("failure-session"), failure, tools, fixture).runTurn(user(SECRET), new CancellationSource().token()));
            ILlmRuntimePort ok = (request, token) -> stream(answer("OK", null));
            assertInstanceOf(TurnEndReason.Completed.class, loop(new SessionLog("other-session"), ok, tools, fixture).runTurn(user("hi"), new CancellationSource().token()));
            var turns = fixture.all("agent.turn"); assertNotEquals(turns.get(0).getTraceId(), turns.get(1).getTraceId());
            var error = fixture.all("model.request").stream().filter(s -> "AUTH_ERROR".equals(attr(s, "error.type"))).findFirst().orElseThrow();
            assertEquals(StatusCode.ERROR, error.getStatus().getStatusCode());
            assertTrue(error.getEvents().isEmpty()); assertFalse(fixture.spans.getFinishedSpanItems().toString().contains(SECRET));
            fixture.balanced();
        }
    }

    @Test void brokenTelemetryCannotFailAConversation() {
        IRuntimeTelemetry broken = (kind, parent, attrs) -> { throw new IllegalStateException(SECRET); };
        IRuntimeTelemetry brokenOperation = (kind, parent, attrs) -> new IRuntimeTelemetry.Operation() {
            public String traceId() { throw new IllegalStateException(SECRET); }
            public void attribute(String name, Object value) { throw new IllegalStateException(SECRET); }
            public void firstOutput() { throw new IllegalStateException(SECRET); }
            public void usage(TokenUsage usage) { throw new IllegalStateException(SECRET); }
            public void finish(String outcome, String errorType) { throw new IllegalStateException(SECRET); }
        };
        ILlmRuntimePort model = (request, token) -> stream(answer("OK", null));
        for (var telemetry : List.of(broken, brokenOperation)) {
            var log = new SessionLog("safe-session");
            var loop = new ReactLoopAgent("agent", "user", options, log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json),
                    null, null, new ModelContextRegistry(), telemetry);
            assertInstanceOf(TurnEndReason.Completed.class, loop.runTurn(user("hi"), new CancellationSource().token()));
            assertEquals(2, log.deriveMessages().size());
        }
    }

    @Test void sampledOutRequestsStillContributeToMetrics() {
        var exporter = InMemorySpanExporter.create(); var reader = InMemoryMetricReader.create();
        var traces = SdkTracerProvider.builder().setSampler(io.opentelemetry.sdk.trace.samplers.Sampler.alwaysOff())
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        var meters = SdkMeterProvider.builder().registerMetricReader(reader).build();
        try (var telemetry = new OtelRuntimeTelemetry(OpenTelemetrySdk.builder().setTracerProvider(traces).setMeterProvider(meters).build())) {
            var operation = telemetry.start(IRuntimeTelemetry.Kind.MODEL, IRuntimeTelemetry.NONE, Map.of("gen_ai.request.model", "fake-model"));
            operation.usage(new TokenUsage(10, 3)); operation.finish("success", null);
            assertTrue(exporter.getFinishedSpanItems().isEmpty());
            assertTrue(reader.collectAllMetrics().stream().anyMatch(m -> m.getName().equals("gode.model.tokens")));
        }
    }
}
