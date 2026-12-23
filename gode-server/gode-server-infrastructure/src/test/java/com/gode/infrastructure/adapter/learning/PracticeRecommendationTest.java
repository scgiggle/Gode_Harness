package com.gode.infrastructure.adapter.learning;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.catalog.model.CatalogProblem;
import com.gode.domain.learning.recommend.adapter.port.*;
import com.gode.domain.learning.recommend.service.PracticeRecommendationService;
import com.gode.infrastructure.adapter.learning.desktop.DesktopLearningBridge;
import com.gode.infrastructure.adapter.learning.tool.PracticeRecommendationTool;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class PracticeRecommendationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ToolExecutionContext context = new ToolExecutionContext("agent", "user", "session", 1, 1);
    private CatalogProblem problem(String slug, String difficulty, String topic) {
        return new CatalogProblem(slug, slug, slug, slug, difficulty, false, List.of(new CatalogProblem.Tag(topic, topic)));
    }
    private PracticeRecommendationService service() {
        return new PracticeRecommendationService(() -> List.of(problem("two-sum", "简单", "hash"),
                problem("3sum", "中等", "array"), problem("four-sum", "中等", "hash"),
                problem("easy-related", "简单", "hash"), problem("hard-related", "困难", "hash")),
                slug -> List.of(new ISimilarProblemSource.SimilarProblem("3sum", "三数之和", "中等")));
    }
    @Test void declaredArgumentsExecuteThroughRealRuntimeAndReturnCandidateStatuses() throws Exception {
        var registry = new InMemoryToolRegistry();
        registry.register(new PracticeRecommendationTool(service(), (session, slugs, token) -> {
            assertEquals("session", session);
            assertTrue(slugs.contains("3sum"));
            return CompletableFuture.completedFuture(new IPracticeProgressPort.Snapshot(true, true, "snapshot-time",
                    Map.of("3sum", "ac", "four-sum", "notac")));
        }, json));
        var runtime = new DefaultToolRuntime(registry, json);
        var result = runtime.execute(new ToolCallBlock("call", "practice_recommend", "{\"problemSlug\":\"two-sum\"}"),
                context, new CancellationSource().token()).toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertFalse(result.isError(), result.toString());
        var data = json.readTree(((TextBlock) result.content().get(0)).text());
        Map<String, JsonNode> rows = new HashMap<>(); data.path("candidates").forEach(row -> rows.put(row.path("slug").asText(), row));
        assertEquals("ac", rows.get("3sum").path("status").asText());
        assertEquals("notac", rows.get("four-sum").path("status").asText());
        assertEquals("not_started", rows.get("easy-related").path("status").asText());
        assertTrue(rows.get("3sum").path("officialSimilar").asBoolean());
        assertEquals("https://leetcode.cn/problems/3sum/", rows.get("3sum").path("url").asText());
        assertTrue(data.path("instructions").asText().contains("1–3"));
        assertFalse(rows.containsKey("two-sum"));
    }
    @Test void unsyncedAndLoggedOutStatusesStayUnknownAndUnknownArgumentsAreRejected() throws Exception {
        for (var snapshot : List.of(IPracticeProgressPort.Snapshot.unknown(),
                new IPracticeProgressPort.Snapshot(true, false, null, Map.of()))) {
            var tool = new PracticeRecommendationTool(service(), (s, slugs, t) -> CompletableFuture.completedFuture(snapshot), json);
            var args = json.readTree("{\"problemSlug\":\"two-sum\"}");
            tool.validateArguments(args);
            var result = tool.execute("call", args, context, new CancellationSource().token()).toCompletableFuture().join();
            var data = json.readTree(((TextBlock) result.content().get(0)).text());
            data.path("candidates").forEach(row -> assertEquals("unknown", row.path("status").asText()));
            assertThrows(IllegalArgumentException.class, () -> tool.validateArguments(json.readTree("{\"problemSlug\":\"two-sum\",\"owner\":\"other\"}")));
            assertThrows(IllegalArgumentException.class, () -> tool.validateArguments(json.readTree("{\"problemSlug\":1}")));
        }
    }
    @Test void fallbackHasBoundedRealCandidatesAcrossDifficultiesAndReportsOfficialFailure() {
        List<CatalogProblem> all = new ArrayList<>(List.of(problem("two-sum", "简单", "hash")));
        for (int i = 0; i < 45; i++) all.add(problem("related-" + i, List.of("简单", "中等", "困难").get(i % 3), "hash"));
        var service = new PracticeRecommendationService(() -> all, slug -> { throw new IllegalStateException("offline"); });
        var candidates = service.candidates("two-sum");
        assertEquals(12, candidates.problems().size());
        assertNotNull(candidates.warning());
        assertEquals(3, candidates.problems().stream().map(PracticeRecommendationService.Candidate::difficulty).distinct().count());
        assertTrue(candidates.problems().stream().noneMatch(PracticeRecommendationService.Candidate::officialSimilar));
        assertEquals(12, candidates.problems().stream().map(PracticeRecommendationService.Candidate::slug).distinct().count());
        assertThrows(IllegalArgumentException.class, () -> service.candidates("not-in-catalog"));
    }
    @Test void desktopProgressIsBoundToRequestAndOnlyReturnsRequestedSlugs() {
        var bridge = new DesktopLearningBridge();
        AtomicReference<Map<String, Object>> sent = new AtomicReference<>();
        bridge.bind("session", "request", "leetcode:alice", sent::set);
        var result = bridge.read("session", List.of("3sum"), new CancellationSource().token()).toCompletableFuture();
        var frame = sent.get();
        assertEquals("practice_progress", frame.get("operation"));
        assertThrows(IllegalArgumentException.class, () -> bridge.complete("other", "request", frame.get("taskId").toString(), true, json.createObjectNode(), null));
        var payload = json.createObjectNode().put("signedIn", true).put("complete", false);
        payload.putObject("statuses").put("3sum", "ac").put("private-unrequested", "ac");
        bridge.complete("session", "request", frame.get("taskId").toString(), true, payload, null);
        assertEquals(Map.of("3sum", "ac"), result.join().statuses());
        assertFalse(bridge.read("unbound-child", List.of("3sum"), new CancellationSource().token()).toCompletableFuture().join().signedIn());
        bridge.unbind("session", "request");
    }
    @Test void cancelledProgressWaitDoesNotReturnARecommendation() {
        var bridge = new DesktopLearningBridge();
        List<Map<String, Object>> sent = new ArrayList<>();
        bridge.bind("session", "request", "leetcode:alice", sent::add);
        var cancellation = new CancellationSource();
        var result = bridge.read("session", List.of("3sum"), cancellation.token()).toCompletableFuture();
        cancellation.cancel();
        assertEquals("desktop-tool-cancel", sent.get(1).get("type"));
        bridge.complete("session", "request", sent.get(0).get("taskId").toString(), false, null, "cancelled");
        assertThrows(CompletionException.class, result::join);
        bridge.unbind("session", "request");
    }
}
