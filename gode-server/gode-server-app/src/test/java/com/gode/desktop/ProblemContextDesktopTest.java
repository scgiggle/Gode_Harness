package com.gode.desktop;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.service.runtime.ReactLoopAgent;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.approval.ToolApprovalService;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.infrastructure.adapter.learning.desktop.DesktopLearningBridge;
import com.gode.infrastructure.adapter.session.JsonlSessionLogStore;
import com.gode.domain.learning.memory.adapter.repository.ILearningMemoryRepository;
import com.gode.domain.learning.memory.model.LearningMemory;
import com.gode.domain.learning.memory.service.LearningMemoryService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class ProblemContextDesktopTest {
    @TempDir Path root;
    final ObjectMapper json = new ObjectMapper();
    final String token = "isolated_problem_context_test_token";
    final List<GenerateOptions> requests = new CopyOnWriteArrayList<>();
    final HttpClient client = HttpClient.newHttpClient();
    final AgentOptions options = new AgentOptions("fake", "fake", null, null, 128, List.of(), 5);
    final ILlmRuntimePort model = (request, cancellation) -> {
        requests.add(request);
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            boolean sent;
            public void request(long n) { if (!sent) { sent = true;
                subscriber.onNext(new StreamChunk.BlockStart(0, "text"));
                subscriber.onNext(new StreamChunk.TextDelta(0, "OK"));
                subscriber.onNext(new StreamChunk.BlockEnd(0, new TextBlock("OK")));
                subscriber.onNext(new StreamChunk.Finish(new FinishReason.Stop())); subscriber.onComplete();
            }}
            public void cancel() { sent = true; }
        });
    };
    HttpResponse<String> post(DesktopChatServer server, String route, Object data) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/api/chat/" + route))
                .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data))).build(), HttpResponse.BodyHandlers.ofString());
    }
    DesktopChatServer server(JsonlSessionLogStore store, AgentRegistry agents) throws Exception {
        var sessions = new SessionRuntimeRegistry();
        var result = new DesktopChatServer(0, token, options, null, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json),
                store, null, null, new DesktopLearningBridge(), null, sessions, new ToolApprovalService(sessions),
                new ModelContextRegistry(), null, null, agents);
        result.start(); return result;
    }
    Object snapshot(String code) { return Map.of("problem", Map.of("slug", "two-sum", "text", "UNIQUE_STATEMENT"),
            "includeCode", true, "code", Map.of("language", "java", "text", code)); }

    private LearningMemoryService memories(boolean failSave) {
        return new LearningMemoryService(new ILearningMemoryRepository() {
            final Map<String, Map<String, LearningMemory>> data = new ConcurrentHashMap<>();
            public List<LearningMemory> list(String owner) { return List.copyOf(data.getOrDefault(owner, Map.of()).values()); }
            public void save(String owner, LearningMemory memory) {
                if (failSave) throw new IllegalStateException("isolated persistence failure");
                data.computeIfAbsent(owner, ignored -> new ConcurrentHashMap<>()).put(memory.id(), memory);
            }
            public void delete(String owner, String id) { if (data.containsKey(owner)) data.get(owner).remove(id); }
            public void clear(String owner) { data.remove(owner); }
        });
    }

    @Test void memoryChangeIsSentAfterPersistenceWithoutWaitingForTheModelAnswer() throws Exception {
        var agents = new AgentRegistry();
        var memory = memories(false);
        Runnable unregister = agents.registerFactory(c -> new ReactLoopAgent(c.agentId(), c.userId(), c.options(),
                c.session(), c.llm(), c.tools(), null, null, c.modelContexts()));
        try (var store = new JsonlSessionLogStore(root); var server = server(store, agents)) {
            server.learningCoach(null, memory, null);
            String id = json.readTree(post(server, "open", Map.of()).body()).path("sessionId").asText();
            var response = post(server, "turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(),
                    "text", "以后请用 Java 解答。"));
            assertEquals(200, response.statusCode());
            List<JsonNode> events = new ArrayList<>();
            for (String line : response.body().lines().toList()) events.add(json.readTree(line));
            int changed = -1, answer = -1;
            for (int i = 0; i < events.size(); i++) {
                if (events.get(i).path("type").asText().equals("learning-changed")) {
                    assertEquals("memories", events.get(i).path("kind").asText()); changed = i;
                }
                if (events.get(i).path("type").asText().equals("assistant")) answer = i;
            }
            assertTrue(changed >= 0 && answer > changed, response.body());
            assertEquals("以后请用 Java 解答", memory.list("local").get(0).content());
            var ordinary = post(server, "turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(), "text", "请解释二分查找"));
            assertFalse(ordinary.body().contains("learning-changed"));
            assertTrue(ordinary.body().contains("completed"));
        } finally { unregister.run(); }
    }

    @Test void failedMemoryPersistenceDoesNotEmitSuccessOrInterruptChat() throws Exception {
        var agents = new AgentRegistry();
        Runnable unregister = agents.registerFactory(c -> new ReactLoopAgent(c.agentId(), c.userId(), c.options(),
                c.session(), c.llm(), c.tools(), null, null, c.modelContexts()));
        try (var store = new JsonlSessionLogStore(root); var server = server(store, agents)) {
            var memory = memories(true); server.learningCoach(null, memory, null);
            String id = json.readTree(post(server, "open", Map.of()).body()).path("sessionId").asText();
            var response = post(server, "turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(), "text", "我不熟悉动态规划。"));
            assertFalse(response.body().contains("learning-changed"));
            assertTrue(response.body().contains("completed"), response.body());
            assertTrue(memory.list("local").isEmpty());
        } finally { unregister.run(); }
    }

    @Test void httpTurnsAndPhysicalRestartDeduplicateAndKeepUserTranscriptClean() throws Exception {
        var agents = new AgentRegistry();
        Runnable unregister = agents.registerFactory(c -> new ReactLoopAgent(c.agentId(), c.userId(), c.options(),
                c.session(), c.llm(), c.tools(), null, null, c.modelContexts()));
        String id;
        try {
            try (var store = new JsonlSessionLogStore(root); var server = server(store, agents)) {
                id = json.readTree(post(server, "open", Map.of()).body()).path("sessionId").asText();
                for (int i = 0; i < 3; i++) {
                    var response = post(server, "turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(),
                            "text", "question " + i, "problemContext", snapshot("UNIQUE_CODE")));
                    assertEquals(200, response.statusCode()); assertTrue(response.body().contains("completed"), response.body());
                }
                assertEquals(3, requests.size());
                assertEquals(1, requests.get(2).messages().stream().flatMap(m -> m.content().stream()).filter(TextBlock.class::isInstance)
                        .map(TextBlock.class::cast).filter(b -> b.text().contains("UNIQUE_STATEMENT")).count());
                var messages = json.readTree(post(server, "open", Map.of("sessionId", id)).body()).path("messages");
                assertEquals(6, messages.size()); assertTrue(messages.get(0).path("context").asBoolean());
                assertFalse(messages.toString().contains("UNIQUE_STATEMENT"));
            }
            try (var store = new JsonlSessionLogStore(root); var server = server(store, agents)) {
                assertEquals(200, post(server, "open", Map.of("sessionId", id)).statusCode());
                var response = post(server, "turn", Map.of("sessionId", id, "requestId", UUID.randomUUID().toString(),
                        "text", "after restart", "problemContext", snapshot("UNIQUE_CODE")));
                assertTrue(response.body().contains("completed"), response.body());
                assertEquals(1, requests.get(3).messages().stream().flatMap(m -> m.content().stream()).filter(TextBlock.class::isInstance)
                        .map(TextBlock.class::cast).filter(b -> b.text().contains("UNIQUE_CODE")).count());
            }
        } finally { unregister.run(); }
    }

    @Test void rejectsInconsistentSelectionAndMixedLegacyPayload() throws Exception {
        var contradictory = json.valueToTree(Map.of("problemContext", Map.of("problem", Map.of("slug", "a", "text", "b"),
                "includeCode", false, "code", Map.of("language", "java", "text", "x"))));
        assertThrows(IllegalArgumentException.class, () -> ProblemContextRequest.read(contradictory));
        assertThrows(IllegalArgumentException.class, () -> ProblemContextRequest.read(json.valueToTree(
                Map.of("context", "legacy", "problemContext", snapshot("x")))));
        assertNull(ProblemContextRequest.read(json.valueToTree(Map.of("context", "legacy"))));
    }
}
