package com.gode.domain.agent.service.runtime.subagent;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.model.valobj.tool.intercept.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.scope.AgentCapabilityScope;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.subagent.structured.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.*;
import com.gode.domain.agent.service.runtime.tool.schedule.ToolCallScheduler;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class StructuredOutputRuntimeTest {
    final ObjectMapper json = new ObjectMapper();
    final class Fixture implements AutoCloseable {
        final ToolInterceptorRegistry interceptors = new ToolInterceptorRegistry();
        final AgentCapabilityScope scope = new AgentCapabilityScope(new InMemoryToolRegistry(), new ModelContextRegistry(),
                new ToolExecutionListenerRegistry(), interceptors);
        final SubagentServiceTest.MemoryStore store = new SubagentServiceTest.MemoryStore();
        final SessionLog log;
        final ToolExecutionContext context;
        final CancellationSource cancellation = new CancellationSource();
        final AtomicBoolean canComplete = new AtomicBoolean(true);
        final AtomicInteger touches = new AtomicInteger();
        final StructuredSubagentOutput output;
        final IToolRuntimePort runtime;
        Fixture() throws Exception { this(false); }
        Fixture(boolean persistent) throws Exception {
            String id = UUID.randomUUID().toString();
            log = persistent ? SessionLog.open(id, store) : new SessionLog(id);
            context = new ToolExecutionContext("agent", "user", log.sessionId(), 1, 1);
            var schema = new StructuredOutputSchema(json.readTree("{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}},\"required\":[\"ok\"],\"additionalProperties\":false}"));
            output = new StructuredSubagentOutput(scope, log, UUID.randomUUID().toString(), schema, json, canComplete::get);
            scope.context().register(new RuntimeTool() {
                public ToolSchema schema() { return new ToolSchema("touch", "observable side effect", json.createObjectNode()); }
                public boolean isAvailable(ToolExecutionContext c) { return true; }
                public void validateArguments(JsonNode a) {}
                public CompletionStage<ToolExecutionResult> execute(String id, JsonNode a, ToolExecutionContext c, CancellationToken t) {
                    touches.incrementAndGet(); return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of()));
                }
            });
            runtime = output.wrap(scope.runtime(json, IToolApprovalPort.UNAVAILABLE, "agent", "user", log.sessionId()));
        }
        ToolCallPlan.Prepared capture() { return runtime.plan(new ToolCallBlock("repeated", "structured_output", "{\"ok\":true}"),
                context, cancellation.token()).prepare().toCompletableFuture().join(); }
        public void close() { scope.close(); }
    }

    @Test void waitsForFinalPipelineVerdictAndAllowsRetryAfterBlockedResult() throws Exception {
        try (var f = new Fixture()) {
            var block = new AtomicBoolean(true);
            f.interceptors.register(new ToolExecutionInterceptor() {
                public CompletionStage<PostToolDecision> after(ToolInvocation i, ToolExecutionResult result) {
                    return CompletableFuture.completedFuture(block.get() ? PostToolDecision.block("rejected by final policy") : PostToolDecision.accept());
                }
            });
            var first = f.capture(); var raw = first.dispatch().toCompletableFuture().join();
            assertFalse(raw.isError()); assertNull(f.output.captured()); assertEquals(0, f.log.size());
            assertThrows(IllegalStateException.class, () -> f.output.acceptInput(() -> fail("input must be closed")));
            assertTrue(first.complete(raw).toCompletableFuture().join().isError());
            assertNull(f.output.captured()); assertEquals(0, f.log.size());
            var inputAccepted = new AtomicBoolean(); f.output.acceptInput(() -> inputAccepted.set(true)); assertTrue(inputAccepted.get());
            block.set(false);
            assertFalse(f.capture().execute().toCompletableFuture().join().isError());
            assertTrue(f.output.captured().get("ok").asBoolean());
            assertEquals(1, f.log.events().stream().filter(e -> e.data() instanceof SessionEventData.SubagentStructuredResult).count());
        }
    }

    @Test void terminalGuardAlsoBlocksPrePreparedCallsAndLaterCallsInSameBatch() throws Exception {
        try (var f = new Fixture()) {
            var prepared = f.runtime.plan(new ToolCallBlock("early", "touch", "{}"), f.context, f.cancellation.token()).prepare().toCompletableFuture().join();
            var scheduler = new ToolCallScheduler(f.runtime, 4);
            var batch = scheduler.execute(List.of(new ToolCallBlock("capture", "structured_output", "{\"ok\":true}"),
                    new ToolCallBlock("later", "touch", "{}"), new ToolCallBlock("duplicate", "structured_output", "{\"ok\":false}")),
                    f.context, f.cancellation.token(), new ToolCallScheduler.Events() {
                        public void onCall(ToolCallBlock c) {} public void onStarted(ToolCallBlock c) {} public void onResult(ToolCallBlock c, ToolExecutionResult r) {}
                    });
            batch.throwIfFailed();
            assertEquals("STRUCTURED_OUTPUT_CLOSED", batch.results().get(1).errorCode());
            assertTrue(batch.results().get(2).isError());
            assertTrue(prepared.execute().toCompletableFuture().join().isError());
            assertEquals(0, f.touches.get()); assertTrue(f.output.captured().get("ok").asBoolean());
        }
    }

    @Test void cancellationAndPendingInputNeverCommitCapturedArguments() throws Exception {
        try (var f = new Fixture()) {
            f.canComplete.set(false);
            assertEquals("STRUCTURED_INPUT_PENDING", f.capture().execute().toCompletableFuture().join().errorCode());
            assertNull(f.output.captured());
            f.canComplete.set(true);
            var prepared = f.capture(); var raw = prepared.dispatch().toCompletableFuture().join();
            f.cancellation.cancel();
            assertTrue(prepared.complete(raw).toCompletableFuture().join().isError());
            assertNull(f.output.captured()); assertEquals(0, f.log.size());
        }
    }

    @Test void schemaRejectsUnsupportedConstraintsAndValidatesNestedJsonValues() throws Exception {
        var schema = new StructuredOutputSchema(json.readTree("""
                {"type":"object","properties":{
                 "rows":{"type":"array","minItems":1,"maxItems":2,"items":{"type":"object","properties":{
                    "text":{"type":"string","minLength":1,"maxLength":2},
                    "score":{"type":"integer","minimum":0,"maximum":10},
                    "status":{"type":"string","enum":["ok","bad"]}},
                    "required":["text","score","status"],"additionalProperties":false}}},
                 "required":["rows"],"additionalProperties":false}
                """));
        schema.validate(json.readTree("{\"rows\":[{\"text\":\"😀\",\"score\":10,\"status\":\"ok\"}]}"));
        for (String bad : List.of("{}", "{\"rows\":[]}", "{\"rows\":[{\"text\":\"abc\",\"score\":10,\"status\":\"ok\"}]}",
                "{\"rows\":[{\"text\":\"a\",\"score\":10.5,\"status\":\"ok\"}]}", "{\"rows\":[{\"text\":\"a\",\"score\":10,\"status\":\"unknown\"}]}")) {
            var value = json.readTree(bad); assertThrows(IllegalArgumentException.class, () -> schema.validate(value));
        }
        for (String badSchema : List.of("{\"type\":\"string\"}", "{\"type\":\"object\",\"$ref\":\"https://example.com\"}",
                "{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"string\",\"pattern\":\".*\"}}}",
                "{\"type\":\"object\",\"required\":[\"missing\"]}")) {
            var definition = json.readTree(badSchema); assertThrows(IllegalArgumentException.class, () -> new StructuredOutputSchema(definition));
        }
        var huge = json.createObjectNode().put("large", "中".repeat(50000));
        var open = new StructuredOutputSchema(json.readTree("{\"type\":\"object\"}"));
        assertThrows(IllegalArgumentException.class, () -> open.validate(huge));
        var number = new StructuredOutputSchema(json.readTree("{\"type\":\"object\",\"properties\":{\"n\":{\"type\":\"number\"}}}"));
        assertThrows(IllegalArgumentException.class, () -> number.validate(json.createObjectNode().put("n", Double.NaN)));
    }

    @Test void persistenceFailureNeverPublishesCapturedValue() throws Exception {
        try (var f = new Fixture(true)) {
            var prepared = f.capture(); var raw = prepared.dispatch().toCompletableFuture().join();
            f.store.failAppend = true;
            assertThrows(CompletionException.class, () -> prepared.complete(raw).toCompletableFuture().join());
            assertNull(f.output.captured()); assertEquals(0, f.log.size());
            assertThrows(IllegalStateException.class, f.log::assertWritable);
        }
    }
}
