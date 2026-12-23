package com.gode.desktop;

import com.fasterxml.jackson.databind.*;
import com.gode.desktop.model.ModelConfigurationService;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.ModelConfiguration;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.approval.ToolApprovalService;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.PluginManager;
import com.gode.domain.agent.service.runtime.plugin.builtin.ReactLoopPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.BasicCompactionPlugin;
import com.gode.infrastructure.adapter.llm.chatcompletions.ChatCompletionsRuntimeFactory;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.gode.infrastructure.adapter.learning.desktop.DesktopLearningBridge;
import com.gode.infrastructure.adapter.session.JsonlSessionLogStore;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(40)
class AgentPluginDesktopTest {
    @TempDir Path root;
    final ObjectMapper json = new ObjectMapper();
    final String token = "isolated_agent_plugin_test_token_0001";
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    HttpResponse<String> post(int port, String path, Object body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat/" + path))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }

    DesktopChatServer chat(ModelConfigurationService models, JsonlSessionLogStore store,
            AgentRegistry agents, InMemoryToolRegistry tools, ModelContextRegistry contexts) throws IOException {
        var sessions = new SessionRuntimeRegistry();
        var server = new DesktopChatServer(0, token, models.current().settings().loop(), null,
                models.current().runtime(), new DefaultToolRuntime(tools, json), store, null, null,
                new DesktopLearningBridge(), null, sessions, new ToolApprovalService(sessions), contexts, null, null, agents);
        server.modelConfiguration(models);
        server.start();
        return server;
    }

    @Test void streamsThroughPluginPreservesHistoryAcrossModelChangesAndRestart() throws Exception {
        var modelRequests = new CopyOnWriteArrayList<JsonNode>();
        var modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modelServer.createContext("/v1/chat/completions", exchange -> {
            var request = json.readTree(exchange.getRequestBody()); modelRequests.add(request);
            String answer = "answer-" + request.path("model").asText();
            String sse = "data: " + json.writeValueAsString(Map.of("choices", List.of(Map.of("index", 0,
                    "delta", Map.of("content", answer))))) + "\n\n"
                    + "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":10,\"prompt_tokens_details\":{\"cached_tokens\":30}}}\n\n"
                    + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120,\"prompt_tokens_details\":{\"cached_tokens\":60},\"completion_tokens_details\":{\"reasoning_tokens\":5}}}\n\n"
                    + "data: [DONE]\n\n";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (var output = exchange.getResponseBody()) { output.write(sse.getBytes(StandardCharsets.UTF_8)); }
            finally { exchange.close(); }
        });
        modelServer.start();
        var io = Executors.newCachedThreadPool();
        var scheduler = Executors.newSingleThreadScheduledExecutor();
        var failSave = new AtomicBoolean();
        IModelConfigurationStore configuration = new IModelConfigurationStore() {
            public Optional<ModelConfiguration> load() { return Optional.empty(); }
            public void save(ModelConfiguration ignored) throws IOException {
                if (failSave.get()) throw new IOException("isolated failure");
            }
        };
        var environment = Map.of("GODE_DATA_DIR", root.toString(), "GODE_LLM_ENDPOINT",
                "http://127.0.0.1:" + modelServer.getAddress().getPort() + "/v1/chat/completions",
                "GODE_LLM_API_KEY", "fake-local-key", "GODE_LLM_MODEL", "first", "GODE_COMPACTION_ENABLED", "false");
        try {
            var models = new ModelConfigurationService(environment, configuration, new ChatCompletionsRuntimeFactory(json, io, scheduler));
            var agents = new AgentRegistry(); var tools = new InMemoryToolRegistry(); var contexts = new ModelContextRegistry();
            try (var plugins = new PluginManager(tools, new ToolExecutionListenerRegistry(), new ToolInterceptorRegistry(), contexts, agents)) {
                plugins.start(new BasicCompactionPlugin(json));
                plugins.start(new com.gode.domain.agent.service.runtime.plugin.builtin.NoopTelemetryPlugin());
                plugins.start(new ReactLoopPlugin());
                String sessionId;
                try (var store = new JsonlSessionLogStore(root.resolve("sessions")); var server = chat(models, store, agents, tools, contexts)) {
                    var opened = post(server.port(), "open", Map.of()); assertEquals(200, opened.statusCode());
                    sessionId = json.readTree(opened.body()).path("sessionId").asText();
                    var turn = post(server.port(), "turn", Map.of("sessionId", sessionId,
                            "requestId", UUID.randomUUID().toString(), "text", "remember alpha"));
                    assertEquals(200, turn.statusCode());
                    assertTrue(turn.body().contains("answer-first"), turn.body());
                    assertTrue(turn.body().contains("\"reason\":\"completed\""), turn.body());
                    assertTrue(turn.body().contains("\"type\":\"usage\""), turn.body());
                    var usageFrames = new ArrayList<JsonNode>();
                    for (String line : turn.body().lines().toList()) {
                        var frame = json.readTree(line);
                        if ("usage".equals(frame.path("type").asText())) usageFrames.add(frame.path("usage"));
                    }
                    assertEquals(0, usageFrames.get(0).path("latestTurn").path("totals").path("calls").asInt());
                    assertEquals("running", usageFrames.get(0).path("latestTurn").path("status").asText());
                    var finalTurn = usageFrames.get(usageFrames.size() - 1).path("latestTurn");
                    assertEquals("completed", finalTurn.path("status").asText());
                    assertEquals(120, finalTurn.path("totals").path("totalTokens").asLong());
                    var firstUsage = json.readTree(post(server.port(), "open", Map.of("sessionId", sessionId)).body()).path("usage");
                    assertEquals(1, firstUsage.path("calls").asInt());
                    assertEquals(120, firstUsage.path("totalTokens").asLong());
                    assertEquals(60, firstUsage.path("cacheReadTokens").asLong());
                    assertEquals(5, firstUsage.path("reasoningTokens").asLong());
                    assertTrue(modelRequests.get(0).path("stream_options").path("include_usage").asBoolean());
                    var draft = Map.of("endpoint", environment.get("GODE_LLM_ENDPOINT"), "model", "second",
                            "apiKey", "fake-local-key", "compactionEnabled", false);
                    failSave.set(true);
                    assertEquals(503, post(server.port(), "model-settings/save", draft).statusCode());
                    var stillOriginal = post(server.port(), "turn", Map.of("sessionId", sessionId,
                            "requestId", UUID.randomUUID().toString(), "text", "check old model"));
                    assertTrue(stillOriginal.body().contains("answer-first"), stillOriginal.body());
                    failSave.set(false);
                    assertEquals(200, post(server.port(), "model-settings/save", draft).statusCode());
                    var switched = post(server.port(), "turn", Map.of("sessionId", sessionId,
                            "requestId", UUID.randomUUID().toString(), "text", "check new model"));
                    assertTrue(switched.body().contains("answer-second"), switched.body());
                    assertTrue(modelRequests.get(2).path("messages").toString().contains("remember alpha"));
                }
                // Reopen physical logs after closing the old server and its Agent handles.
                try (var store = new JsonlSessionLogStore(root.resolve("sessions")); var server = chat(models, store, agents, tools, contexts)) {
                    var restored = post(server.port(), "open", Map.of("sessionId", sessionId));
                    assertEquals(200, restored.statusCode());
                    assertTrue(restored.body().contains("remember alpha"));
                    assertTrue(restored.body().contains("answer-second"));
                    var restoredUsage = json.readTree(restored.body()).path("usage");
                    assertEquals(3, restoredUsage.path("calls").asInt());
                    assertEquals(360, restoredUsage.path("totalTokens").asLong());
                    assertEquals(180, restoredUsage.path("cacheReadTokens").asLong());
                    assertFalse(restoredUsage.path("legacyUntracked").asBoolean());
                    assertEquals(3, restoredUsage.path("latestTurn").path("turn").asLong());
                    assertEquals(120, restoredUsage.path("latestTurn").path("totals").path("totalTokens").asLong());
                    assertEquals("completed", restoredUsage.path("latestTurn").path("status").asText());
                    var turn = post(server.port(), "turn", Map.of("sessionId", sessionId,
                            "requestId", UUID.randomUUID().toString(), "text", "continue"));
                    assertTrue(turn.body().contains("\"reason\":\"completed\""), turn.body());
                    assertEquals(4, modelRequests.size());
                    assertEquals(200, post(server.port(), "delete", Map.of("sessionId", sessionId)).statusCode());
                    assertFalse(Files.exists(store.logPath(sessionId)));
                }
            }
        } finally {
            modelServer.stop(0); io.shutdownNow(); scheduler.shutdownNow();
        }
    }

    @Test void springBootStartsWithIsolatedPluginAssemblyAndShutsDownCleanly() throws Exception {
        Path data = root.resolve("boot");
        Path log = root.resolve("boot.log");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"), "com.gode.Application");
        var environment = builder.environment();
        environment.keySet().removeIf(key -> key.startsWith("GODE_") || key.startsWith("SPRING_"));
        environment.put("GODE_DATA_DIR", data.toString());
        environment.put("GODE_DESKTOP_MANAGED", "true");
        environment.put("GODE_DESKTOP_PARENT_PID", Long.toString(ProcessHandle.current().pid()));
        environment.put("GODE_CHAT_PORT", "0"); environment.put("GODE_CATALOG_PORT", "0");
        environment.put("GODE_AGENT_LOOP", "react-loop");
        builder.redirectErrorStream(true).redirectOutput(log.toFile());
        var child = builder.start();
        try {
            Path connection = data.resolve("backend-connection.json");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (child.isAlive() && !Files.exists(connection) && System.nanoTime() < deadline) Thread.sleep(50);
            assertTrue(Files.exists(connection), () -> readLog(log));
            var address = json.readTree(connection.toFile());
            var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                            + address.path("chatPort").asInt() + "/api/chat/status"))
                    .header("Authorization", "Bearer " + address.path("token").asText()).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            child.getOutputStream().write("shutdown\n".getBytes(StandardCharsets.UTF_8)); child.getOutputStream().flush();
            assertTrue(child.waitFor(10, TimeUnit.SECONDS), () -> readLog(log));
            assertEquals(0, child.exitValue(), () -> readLog(log));
            assertFalse(Files.exists(connection));
        } finally {
            if (child.isAlive()) { child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); }
        }
    }

    @Test void springChatExportsActualLoopTracesAndMetricsWithoutConversationBodies() throws Exception {
        var traceBodies = new CopyOnWriteArrayList<String>(); var metricBodies = new CopyOnWriteArrayList<String>();
        var collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        collector.createContext("/", exchange -> {
            String content = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
            if (exchange.getRequestURI().getPath().equals("/v1/traces")) traceBodies.add(content);
            if (exchange.getRequestURI().getPath().equals("/v1/metrics")) metricBodies.add(content);
            exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
            exchange.sendResponseHeaders(200, -1); exchange.close();
        });
        var model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            String data = "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"OTEL_TEST_OK\"}}]}\n\n"
                    + "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":3,\"total_tokens\":13,"
                    + "\"prompt_tokens_details\":{\"cached_tokens\":0,\"cache_write_tokens\":0}}}\n\n"
                    + "data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream"); exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) { out.write(data.getBytes(StandardCharsets.UTF_8)); }
            finally { exchange.close(); }
        });
        collector.start(); model.start();
        Process child = null; Path data = root.resolve("otel-boot"); Path log = root.resolve("otel-boot.log");
        try {
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"), "com.gode.Application");
            var environment = builder.environment();
            environment.keySet().removeIf(k -> k.startsWith("GODE_") || k.startsWith("SPRING_") || k.startsWith("OTEL_"));
            environment.put("GODE_DATA_DIR", data.toString()); environment.put("GODE_DESKTOP_MANAGED", "true");
            environment.put("GODE_DESKTOP_PARENT_PID", Long.toString(ProcessHandle.current().pid()));
            environment.put("GODE_CHAT_PORT", "0"); environment.put("GODE_CATALOG_PORT", "0");
            environment.put("GODE_COMPACTION_ENABLED", "false"); environment.put("GODE_OTEL_ENABLED", "true");
            environment.put("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:" + collector.getAddress().getPort());
            environment.put("OTEL_METRIC_EXPORT_INTERVAL", "1000"); environment.put("GODE_LLM_INCLUDE_USAGE", "true");
            environment.put("GODE_LLM_ENDPOINT", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1/chat/completions");
            environment.put("GODE_LLM_API_KEY", "FAKE_KEY_MUST_NOT_LEAK"); environment.put("GODE_LLM_MODEL", "otel-fake-model");
            builder.redirectErrorStream(true).redirectOutput(log.toFile()); child = builder.start();
            Path connection = data.resolve("backend-connection.json"); long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (child.isAlive() && !Files.exists(connection) && System.nanoTime() < deadline) Thread.sleep(50);
            assertTrue(Files.exists(connection), () -> readLog(log));
            var address = json.readTree(connection.toFile()); String auth = address.path("token").asText();
            String url = "http://127.0.0.1:" + address.path("chatPort").asInt() + "/api/chat/";
            var open = client.send(HttpRequest.newBuilder(URI.create(url + "open")).header("Authorization", "Bearer " + auth)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, open.statusCode()); String sessionId = json.readTree(open.body()).path("sessionId").asText();
            var response = client.send(HttpRequest.newBuilder(URI.create(url + "turn")).timeout(Duration.ofSeconds(10))
                    .header("Authorization", "Bearer " + auth).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("sessionId", sessionId,
                            "requestId", UUID.randomUUID().toString(), "text", "PRIVATE_CONVERSATION_MUST_NOT_LEAK")))).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode()); assertTrue(response.body().contains("OTEL_TEST_OK"), response.body());
            assertTrue(response.body().contains("\"reason\":\"completed\""), response.body());
            child.getOutputStream().write("shutdown\n".getBytes(StandardCharsets.UTF_8)); child.getOutputStream().flush();
            assertTrue(child.waitFor(12, TimeUnit.SECONDS), () -> readLog(log)); assertEquals(0, child.exitValue(), () -> readLog(log));
            assertTrue(traceBodies.stream().anyMatch(b -> b.contains("agent.turn") && b.contains(sessionId)), () -> readLog(log));
            assertTrue(traceBodies.stream().anyMatch(b -> b.contains("model.request") && b.contains("otel-fake-model")));
            assertTrue(metricBodies.stream().anyMatch(b -> b.contains("gode.model.tokens")), () -> readLog(log));
            assertFalse(traceBodies.toString().contains("PRIVATE_CONVERSATION_MUST_NOT_LEAK"));
            assertFalse(traceBodies.toString().contains("OTEL_TEST_OK")); assertFalse(traceBodies.toString().contains("FAKE_KEY_MUST_NOT_LEAK"));
            assertTrue(readLog(log).contains("traceId="), () -> readLog(log));
        } finally {
            if (child != null && child.isAlive()) { child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); }
            collector.stop(0); model.stop(0);
        }
    }

    @Test void configuredPluginsDelegateThroughRealHttpLoopAndKeepChildHistorySeparate() throws Exception {
        Path data = root.resolve("subagents"), log = root.resolve("subagents.log");
        Files.createDirectories(data.resolve("config"));
        Files.writeString(data.resolve("config/harness-plugins.json"), """
                {"plugins":[
                  {"id":"tool-echo","enabled":false},
                  {"id":"learning-tools","enabled":false},
                  {"id":"subagents","config":{"maxConcurrent":2,"profiles":[
                    {"id":"review","prompt":"Review only the supplied task.","tools":[],"maxSteps":4}
                  ]}}
                ]}
                """);
        var parentRequests = new java.util.concurrent.atomic.AtomicInteger();
        var forkRequested = new AtomicBoolean();
        var structuredRequested = new AtomicBoolean();
        var childRequests = new CopyOnWriteArrayList<JsonNode>();
        var model = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        model.createContext("/v1/chat/completions", exchange -> {
            var request = json.readTree(exchange.getRequestBody());
            Map<String, Object> delta;
            String finish;
            if (java.util.stream.StreamSupport.stream(request.path("tools").spliterator(), false)
                    .anyMatch(t -> t.path("function").path("name").asText().equals("structured_output"))) {
                childRequests.add(request);
                delta = Map.of("tool_calls", List.of(Map.of("index", 0, "id", "capture-http", "type", "function", "function",
                        Map.of("name", "structured_output", "arguments", "{\"correct\":false,\"issues\":[\"STRUCTURED_HTTP_ISSUE\"]}"))));
                finish = "tool_calls";
            } else if (request.path("tools").isEmpty()) {
                childRequests.add(request); delta = Map.of("content", "CHILD_HTTP_RESULT"); finish = "stop";
            } else if (request.path("messages").toString().contains("STRUCTURED_HTTP_CURRENT") && structuredRequested.compareAndSet(false, true)) {
                String args = "{\"action\":\"spawn\",\"profile\":\"review\",\"task\":\"Review the supplied code\","
                        + "\"outputSchema\":{\"type\":\"object\",\"properties\":{\"correct\":{\"type\":\"boolean\"},"
                        + "\"issues\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"correct\",\"issues\"],\"additionalProperties\":false}}";
                delta = Map.of("tool_calls", List.of(Map.of("index", 0, "id", "structured-http", "type", "function", "function",
                        Map.of("name", "subagent", "arguments", args)))); finish = "tool_calls";
            } else if (request.path("messages").toString().contains("FORK_HTTP_CURRENT") && forkRequested.compareAndSet(false, true)) {
                delta = Map.of("tool_calls", List.of(Map.of("index", 0, "id", "fork-http", "type", "function", "function",
                        Map.of("name", "fork_agent", "arguments", "{\"profile\":\"review\",\"task\":\"Analyze the earlier discussion\"}"))));
                finish = "tool_calls";
            } else if (parentRequests.incrementAndGet() == 1) {
                var calls = new ArrayList<Map<String, Object>>();
                for (int i = 0; i < 2; i++) calls.add(Map.of("index", i, "id", "delegate-" + i, "type", "function", "function",
                        Map.of("name", "subagent", "arguments", "{\"action\":\"spawn\",\"profile\":\"review\",\"task\":\"standalone task\"}")));
                delta = Map.of("tool_calls", calls); finish = "tool_calls";
            } else { delta = Map.of("content", request.path("messages").toString().contains("STRUCTURED_HTTP_ISSUE") ? "STRUCTURED_COLLABORATION_OK"
                    : request.toString().contains("CHILD_HTTP_RESULT") ? "COLLABORATION_OK" : "waiting"); finish = "stop"; }
            String sse = "data: " + json.writeValueAsString(Map.of("choices", List.of(Map.of("index", 0, "delta", delta)))) + "\n\n"
                    + "data: " + json.writeValueAsString(Map.of("choices", List.of(Map.of("index", 0, "delta", Map.of(), "finish_reason", finish))))
                    + "\n\ndata: [DONE]\n\n";
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream"); exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) { out.write(sse.getBytes(StandardCharsets.UTF_8)); }
            finally { exchange.close(); }
        });
        model.start(); Process child = null;
        try {
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Dfile.encoding=UTF-8", "-cp", System.getProperty("java.class.path"), "com.gode.Application");
            var env = builder.environment(); env.keySet().removeIf(key -> key.startsWith("GODE_") || key.startsWith("SPRING_") || key.startsWith("OTEL_"));
            env.put("GODE_DATA_DIR", data.toString()); env.put("GODE_DESKTOP_MANAGED", "true");
            env.put("GODE_DESKTOP_PARENT_PID", Long.toString(ProcessHandle.current().pid()));
            env.put("GODE_CHAT_PORT", "0"); env.put("GODE_CATALOG_PORT", "0"); env.put("GODE_COMPACTION_ENABLED", "false");
            env.put("GODE_LLM_ENDPOINT", "http://127.0.0.1:" + model.getAddress().getPort() + "/v1/chat/completions");
            env.put("GODE_LLM_API_KEY", "isolated-test"); env.put("GODE_LLM_MODEL", "fake-subagent-model");
            builder.redirectErrorStream(true).redirectOutput(log.toFile()); child = builder.start();
            Path connection = data.resolve("backend-connection.json"); long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (child.isAlive() && !Files.exists(connection) && System.nanoTime() < deadline) Thread.sleep(50);
            assertTrue(Files.exists(connection), () -> readLog(log));
            var address = json.readTree(connection.toFile()); String auth = address.path("token").asText();
            String url = "http://127.0.0.1:" + address.path("chatPort").asInt() + "/api/chat/";
            java.util.function.BiFunction<String, Object, HttpResponse<String>> post = (path, value) -> {
                try { return client.send(HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(12))
                        .header("Authorization", "Bearer " + auth).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(value))).build(), HttpResponse.BodyHandlers.ofString()); }
                catch (Exception failure) { throw new RuntimeException(failure); }
            };
            var open = post.apply("open", Map.of()); assertEquals(200, open.statusCode());
            String id = json.readTree(open.body()).path("sessionId").asText();
            var response = post.apply("turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(), "text", "PARENT_HTTP_PRIVATE"));
            assertTrue(response.body().contains("COLLABORATION_OK"), response.body());
            assertTrue(response.body().contains("\"reason\":\"completed\""), response.body());
            assertEquals(2, childRequests.size()); assertFalse(childRequests.toString().contains("PARENT_HTTP_PRIVATE"));
            var history = post.apply("history", Map.of()); assertEquals(1, json.readTree(history.body()).path("sessions").size());
            try (var files = Files.list(data.resolve("sessions/subagents"))) { assertEquals(2, files.filter(Files::isDirectory).count()); }
            // Model saving creates candidates before disposing old scoped handles; no duplicate owner is published.
            var saved = post.apply("model-settings/save", Map.of("endpoint", env.get("GODE_LLM_ENDPOINT"), "apiKey", "isolated-test", "model", "fake-subagent-model",
                    "compactionEnabled", false));
            assertEquals(200, saved.statusCode(), saved.body());
            var next = post.apply("turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(), "text", "continue"));
            assertTrue(next.body().contains("COLLABORATION_OK"), next.body());
            assertEquals(2, childRequests.size());
            var fork = post.apply("turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(), "text", "FORK_HTTP_CURRENT"));
            assertTrue(fork.body().contains("\"reason\":\"completed\""), fork.body());
            assertEquals(3, childRequests.size());
            assertTrue(childRequests.get(2).path("messages").toString().contains("PARENT_HTTP_PRIVATE"));
            assertFalse(childRequests.get(2).path("messages").toString().contains("FORK_HTTP_CURRENT"));
            assertTrue(fork.body().contains("fork_agent"), fork.body());
            var structured = post.apply("turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(), "text", "STRUCTURED_HTTP_CURRENT"));
            assertTrue(structured.body().contains("\"reason\":\"completed\""), structured.body());
            assertTrue(structured.body().contains("STRUCTURED_COLLABORATION_OK"), structured.body());
            assertEquals(4, childRequests.size());
            child.getOutputStream().write("shutdown\n".getBytes(StandardCharsets.UTF_8)); child.getOutputStream().flush();
            assertTrue(child.waitFor(10, TimeUnit.SECONDS), () -> readLog(log)); assertEquals(0, child.exitValue(), () -> readLog(log));
        } finally { if (child != null && child.isAlive()) { child.destroyForcibly(); child.waitFor(5, TimeUnit.SECONDS); } model.stop(0); }
    }

    private static String readLog(Path path) {
        try { return Files.readString(path); }
        catch (IOException failure) { return failure.toString(); }
    }
}
