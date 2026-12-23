package com.gode.infrastructure.adapter.telemetry;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.model.valobj.llm.TokenUsage;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class OtelExportTest {
    @Test void sendsBothSignalsUsingOtlpHttpAndFlushesOnShutdown() throws Exception {
        var paths = new CopyOnWriteArrayList<String>(); var bodies = new CopyOnWriteArrayList<String>();
        var types = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath()); types.add(exchange.getRequestHeaders().getFirst("Content-Type"));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1));
            exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
            exchange.sendResponseHeaders(200, -1); exchange.close();
        });
        server.start();
        try {
            var settings = OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "true", "OTEL_SERVICE_NAME", "isolated-otel-test",
                    "OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort()));
            try (var telemetry = OtelRuntimeTelemetry.create(settings)) {
                var turn = telemetry.start(IRuntimeTelemetry.Kind.TURN, IRuntimeTelemetry.NONE, Map.of("session.id", "otlp-session", "body", "SHOULD_NOT_BE_SENT"));
                var model = telemetry.start(IRuntimeTelemetry.Kind.MODEL, turn, Map.of("gen_ai.request.model", "fake-model"));
                model.firstOutput(); model.usage(new TokenUsage(10, 3)); model.finish("success", null); model.finish("error", "DUPLICATE");
                turn.finish("completed", null);
            }
            assertTrue(paths.contains("/v1/traces")); assertTrue(paths.contains("/v1/metrics"));
            assertTrue(types.stream().allMatch(t -> t.equals("application/x-protobuf")));
            assertTrue(bodies.stream().anyMatch(b -> b.contains("otlp-session")));
            assertTrue(bodies.stream().anyMatch(b -> b.contains("gode.model.tokens")));
            assertFalse(bodies.toString().contains("SHOULD_NOT_BE_SENT")); assertFalse(bodies.toString().contains("DUPLICATE"));
        } finally { server.stop(0); }
    }

    @Test void aSlowOrFailedCollectorDoesNotBlockOperationCompletion() throws Exception {
        var request = new CountDownLatch(1); var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var executor = Executors.newCachedThreadPool(); server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes(); request.countDown(); release.await(5, TimeUnit.SECONDS);
                exchange.sendResponseHeaders(503, -1);
            } catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
            finally { exchange.close(); }
        });
        server.start();
        var settings = OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "true", "OTEL_METRIC_EXPORT_INTERVAL", "1000",
                "OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort()));
        try (var telemetry = OtelRuntimeTelemetry.create(settings)) {
            telemetry.start(IRuntimeTelemetry.Kind.TURN, IRuntimeTelemetry.NONE, Map.of()).finish("completed", null);
            assertTrue(request.await(5, TimeUnit.SECONDS));
            // Export worker is held in the receiver; runtime observations still settle immediately.
            assertTimeout(Duration.ofSeconds(1), () -> {
                for (int i = 0; i < 20; i++) telemetry.start(IRuntimeTelemetry.Kind.TURN, IRuntimeTelemetry.NONE, Map.of()).finish("completed", null);
            });
            release.countDown();
        } finally { release.countDown(); server.stop(0); executor.shutdownNow(); }
    }

    @Test void validatesConfigurationWithoutOpeningAnythingWhenDisabled() {
        assertFalse(OtelSettings.fromEnvironment(Map.of()).enabled());
        assertFalse(OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "false", "OTEL_EXPORTER_OTLP_ENDPOINT", "invalid")).enabled());
        assertThrows(IllegalArgumentException.class, () -> OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "maybe")));
        assertThrows(IllegalArgumentException.class, () -> OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "true", "OTEL_EXPORTER_OTLP_ENDPOINT", "http://user:secret@localhost:4318")));
        assertThrows(IllegalArgumentException.class, () -> OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "true", "GODE_OTEL_TRACE_SAMPLE_RATIO", "NaN")));
        assertThrows(IllegalArgumentException.class, () -> OtelSettings.fromEnvironment(Map.of("GODE_OTEL_ENABLED", "true", "OTEL_METRIC_EXPORT_INTERVAL", "-1")));
    }
}
