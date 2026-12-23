package com.gode.infrastructure.adapter.telemetry;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.telemetry.TelemetryLlmCall;
import com.gode.infrastructure.adapter.telemetry.modelcall.*;
import com.gode.infrastructure.adapter.llm.chatcompletions.ChatCompletionsRuntimeFactory;
import com.gode.infrastructure.adapter.learning.memory.LearningMemoryLlmRuntime;
import com.gode.domain.learning.memory.adapter.repository.ILearningMemoryRepository;
import com.gode.domain.learning.memory.model.LearningMemory;
import com.gode.domain.learning.memory.service.LearningMemoryService;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ModelCallRecordingTest {
    @TempDir Path temp;
    final ObjectMapper json = new ObjectMapper();
    final RuntimeTelemetryTest helper = new RuntimeTelemetryTest();
    GenerateOptions request(String text) {
        return new GenerateOptions("chatcompletions", "test-model", null, List.of(helper.user(text)), List.of(), null, 64, List.of(), "session");
    }
    final class Fixture implements AutoCloseable {
        final InMemorySpanExporter spans = InMemorySpanExporter.create();
        final LocalModelCallRecords records;
        final OtelRuntimeTelemetry telemetry;
        Fixture(ModelCallRecordSettings settings) {
            records = new LocalModelCallRecords(settings, json);
            var provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
            telemetry = new OtelRuntimeTelemetry(OpenTelemetrySdk.builder().setTracerProvider(provider)
                    .setMeterProvider(SdkMeterProvider.builder().build()).build(), records);
        }
        Fixture() { this(new ModelCallRecordSettings(true, temp.resolve("records"), 262144, 7, 1000, 32)); }
        LlmCallResult call(ILlmRuntimePort model, GenerateOptions request, CancellationSource cancellation, String purpose, int attempt) throws Exception {
            return TelemetryLlmCall.collect(model, request, cancellation.token(), c -> {}, telemetry, IRuntimeTelemetry.NONE, purpose, attempt)
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        List<JsonNode> files() throws Exception {
            records.close();
            if (!Files.exists(temp.resolve("records"))) return List.of();
            try (var files = Files.list(temp.resolve("records"))) {
                var result = new ArrayList<JsonNode>();
                for (Path p : files.filter(p -> p.toString().endsWith(".json")).toList()) result.add(json.readTree(p.toFile()));
                return result;
            }
        }
        public void close() { records.close(); telemetry.close(); }
    }

    @Test void linksEachAttemptToItsOwnSnapshotWithoutExportingBodies() throws Exception {
        try (var f = new Fixture()) {
            ILlmRuntimePort model = (r, token) -> helper.stream(helper.answer("PRIVATE_OUTPUT", new TokenUsage(10, 2)));
            f.call(model, request("PRIVATE_INPUT"), new CancellationSource(), "chat", 1);
            f.call(model, request("PRIVATE_SUMMARY_INPUT"), new CancellationSource(), "summary", 1);
            f.call(model, request("PRIVATE_RETRY_INPUT"), new CancellationSource(), "chat", 2);
            var files = f.files(); assertEquals(3, files.size());
            var ids = new HashSet<String>();
            for (var span : f.spans.getFinishedSpanItems()) {
                String id = span.getAttributes().get(AttributeKey.stringKey("gode.model.record.id"));
                assertNotNull(id); assertTrue(ids.add(id));
                var record = files.stream().filter(v -> v.path("id").asText().equals(id)).findFirst().orElseThrow();
                assertEquals(span.getTraceId(), record.path("traceId").asText());
                assertEquals(span.getSpanId(), record.path("spanId").asText());
                assertEquals("session", record.path("sessionId").asText());
                assertEquals("PRIVATE_OUTPUT", record.path("output").path("content").get(0).path("text").asText());
                assertEquals("queued", span.getAttributes().get(AttributeKey.stringKey("gode.model.record.status")));
            }
            assertTrue(files.stream().anyMatch(v -> v.path("purpose").asText().equals("summary")));
            assertTrue(files.stream().anyMatch(v -> v.path("attempt").asInt() == 2));
            assertFalse(f.spans.getFinishedSpanItems().toString().contains("PRIVATE_"));
        }
    }

    @Test void capturesActualEncodedRequestAfterMemoryInjectionAndExcludesHttpCredentials() throws Exception {
        var seen = new AtomicReference<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            assertEquals("Bearer HEADER_SECRET_NEVER_RECORDED", exchange.getRequestHeaders().getFirst("Authorization"));
            seen.set(json.readTree(exchange.getRequestBody()));
            byte[] bytes = ("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"OK\"}}]}\n\n"
                    + "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream"); exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        var io = Executors.newFixedThreadPool(2); var timer = Executors.newSingleThreadScheduledExecutor();
        try (var f = new Fixture(); var factory = new ChatCompletionsRuntimeFactory(json, io, timer)) {
            var options = new LlmRuntimeOptions(new LlmConnectionOptions(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions"),
                    "HEADER_SECRET_NEVER_RECORDED", Duration.ofSeconds(2), Duration.ofSeconds(3), Duration.ofSeconds(3)), "max_tokens", true, false, true);
            ILearningMemoryRepository memoryRepository = new ILearningMemoryRepository() {
                public List<LearningMemory> list(String owner) { return List.of(new LearningMemory("m", "preference", "我更喜欢中文解释", "old", "2026-11-26")); }
                public void save(String owner, LearningMemory m) {}
                public void delete(String owner, String id) {}
                public void clear(String owner) {}
            };
            var runtime = new LearningMemoryLlmRuntime(factory.create(options), session -> "local", new LearningMemoryService(memoryRepository));
            assertInstanceOf(FinishReason.Stop.class, f.call(runtime, request("hello"), new CancellationSource(), "chat", 1).finish());
            var file = f.files().get(0);
            assertEquals("chat-completions", file.path("requestFormat").asText());
            assertEquals(seen.get(), file.path("request"));
            assertTrue(file.path("request").path("messages").get(0).path("content").asText().contains("我更喜欢中文解释"));
            assertTrue(file.path("request").path("stream_options").path("include_usage").asBoolean());
            assertFalse(file.toString().contains("HEADER_SECRET_NEVER_RECORDED"));
            assertFalse(file.toString().contains("127.0.0.1:"));
        } finally { server.stop(0); io.shutdownNow(); timer.shutdownNow(); }
    }

    @Test void failedStreamRetainsObservedPartialOutputWithoutExceptionMessage() throws Exception {
        try (var f = new Fixture()) {
            ILlmRuntimePort model = (r, token) -> s -> s.onSubscribe(new Flow.Subscription() {
                public void request(long n) {
                    s.onNext(new StreamChunk.BlockStart(0, "text")); s.onNext(new StreamChunk.TextDelta(0, "partial answer"));
                    s.onError(new IllegalStateException("EXCEPTION_MESSAGE_NOT_RECORDED"));
                }
                public void cancel() {}
            });
            assertThrows(ExecutionException.class, () -> f.call(model, request("question"), new CancellationSource(), "chat", 1));
            var file = f.files().get(0);
            assertEquals("error", file.path("outcome").asText()); assertTrue(file.path("output").path("partial").asBoolean());
            assertTrue(file.path("output").toString().contains("partial answer"));
            assertFalse(file.toString().contains("EXCEPTION_MESSAGE_NOT_RECORDED"));
        }
    }

    @Test void cancellationRetainsPartialResultAndIsNotMisclassifiedAsSuccess() throws Exception {
        try (var f = new Fixture()) {
            var source = new CancellationSource();
            ILlmRuntimePort model = (r, token) -> s -> s.onSubscribe(new Flow.Subscription() {
                public void request(long n) {
                    s.onNext(new StreamChunk.BlockStart(0, "text")); s.onNext(new StreamChunk.TextDelta(0, "interrupted answer")); source.cancel();
                }
                public void cancel() {}
            });
            assertInstanceOf(FinishReason.Aborted.class, f.call(model, request("q"), source, "chat", 1).finish());
            var file = f.files().get(0);
            assertEquals("cancelled", file.path("outcome").asText()); assertEquals("aborted", file.path("output").path("finishReason").asText());
            assertTrue(file.path("output").toString().contains("interrupted answer"));
        }
    }

    @Test void redactsStructuredArgumentsAndCommonTextSecretsButKeepsUsefulContent() throws Exception {
        try (var f = new Fixture()) {
            var input = new GenerateOptions("chatcompletions", "model", null, List.of(
                    helper.user("Authorization: Bearer AUTH_SECRET_VALUE; password=PASSWORD_SECRET_VALUE"),
                    new Message.Assistant("call", List.of(new ToolCallBlock("T", "read", "{\"apiKey\":\"NESTED_SECRET_VALUE\",\"safe\":\"visible\"}")), new MessageSource.Model("p", "m"))),
                    List.of(), null, 64, List.of(), "s");
            f.call((r, t) -> helper.stream(helper.answer("api_key=OUTPUT_SECRET_VALUE", null)), input, new CancellationSource(), "chat", 1);
            var file = f.files().get(0); String body = file.toString();
            for (String secret : List.of("AUTH_SECRET_VALUE", "PASSWORD_SECRET_VALUE", "NESTED_SECRET_VALUE", "OUTPUT_SECRET_VALUE")) assertFalse(body.contains(secret));
            assertTrue(body.contains("visible")); assertTrue(file.path("redacted").asBoolean());
        }
    }

    @Test void largeUnicodeSnapshotsRemainValidJsonAndRespectFinalByteLimit() throws Exception {
        try (var f = new Fixture(new ModelCallRecordSettings(true, temp.resolve("records"), 16384, 7, 20, 4))) {
            f.call((r,t) -> helper.stream(helper.answer("牙齿🦷\"\\\n".repeat(30000), null)), request("上下文🦷".repeat(30000)), new CancellationSource(), "chat", 1);
            var file = f.files().get(0); assertTrue(file.path("truncated").asBoolean());
            Path path = Path.of(f.spans.getFinishedSpanItems().get(0).getAttributes().get(AttributeKey.stringKey("gode.model.record.file")));
            assertTrue(Files.size(path) <= 16384);
        }
    }

    @Test void disabledRecordingCreatesNoDirectoryOrTraceLinks() throws Exception {
        Path root = temp.resolve("disabled");
        assertTrue(ModelCallRecordSettings.fromEnvironment(Map.of(), root).enabled());
        var disabled = ModelCallRecordSettings.fromEnvironment(Map.of("GODE_MODEL_RECORDING_ENABLED", "false"), root);
        assertFalse(disabled.enabled());
        try (var f = new Fixture(disabled)) {
            f.call((r,t) -> helper.stream(helper.answer("OK", null)), request("q"), new CancellationSource(), "chat", 1);
            assertFalse(Files.exists(root));
            assertNull(f.spans.getFinishedSpanItems().get(0).getAttributes().get(AttributeKey.stringKey("gode.model.record.id")));
        }
    }

    @Test void diskFailureDoesNotFailModelAndQueuedDoesNotClaimSaved() throws Exception {
        Path root = temp.resolve("not-directory"); Files.writeString(root, "existing file");
        try (var f = new Fixture(new ModelCallRecordSettings(true, root, 16384, 7, 20, 4))) {
            assertInstanceOf(FinishReason.Stop.class, f.call((r,t) -> helper.stream(helper.answer("OK", null)), request("q"), new CancellationSource(), "chat", 1).finish());
            f.records.close();
            var span = f.spans.getFinishedSpanItems().get(0);
            assertEquals("success", span.getAttributes().get(AttributeKey.stringKey("gode.outcome")));
            assertEquals("queued", span.getAttributes().get(AttributeKey.stringKey("gode.model.record.status")));
            assertEquals("existing file", Files.readString(root));
        }
    }

    @Test void closedWriterDropsDiagnosticRecordWithoutChangingOutcome() throws Exception {
        try (var f = new Fixture()) {
            ILlmRuntimePort model = (r,t) -> {
                f.records.close(); return helper.stream(helper.answer("OK", null));
            };
            assertInstanceOf(FinishReason.Stop.class, f.call(model, request("q"), new CancellationSource(), "chat", 1).finish());
            var span = f.spans.getFinishedSpanItems().get(0);
            assertEquals("dropped", span.getAttributes().get(AttributeKey.stringKey("gode.model.record.status")));
            assertEquals("success", span.getAttributes().get(AttributeKey.stringKey("gode.outcome")));
        }
    }

    @Test void retentionLimitsOwnFilesAndPreservesUnrelatedFiles() throws Exception {
        Path root = temp.resolve("records"); Files.createDirectories(root);
        Path unrelated = root.resolve("notes.json"); Files.writeString(unrelated, "keep");
        Path old = root.resolve(UUID.randomUUID() + ".json");
        Files.writeString(old, "{\"schema\":\"gode-model-call/v1\"}");
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(Duration.ofDays(3))));
        try (var f = new Fixture(new ModelCallRecordSettings(true, root, 16384, 1, 2, 32))) {
            for (int i=0;i<5;i++) f.call((r,t) -> helper.stream(helper.answer("OK", null)), request("q"), new CancellationSource(), "chat", i+1);
            f.records.close();
            assertFalse(Files.exists(old)); assertEquals("keep", Files.readString(unrelated));
            try (var paths = Files.list(root)) { assertEquals(2, paths.filter(p -> p.getFileName().toString().matches("[0-9a-f-]{36}\\.json")).count()); }
        }
    }
}
