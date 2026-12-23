package com.gode.domain.agent.service.runtime.subagent;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import static com.gode.domain.agent.service.runtime.subagent.SubagentServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class StructuredSubagentServiceTest {
    final ObjectMapper json = new ObjectMapper();
    JsonNode schema() throws Exception { return json.readTree("""
            {"type":"object","properties":{"correct":{"type":"boolean"},"issues":{"type":"array","items":{"type":"string"}}},
             "required":["correct","issues"],"additionalProperties":false}
            """); }
    static List<StreamChunk> capture(String args) {
        var call = new ToolCallBlock("capture-reused-id", "structured_output", args);
        return List.of(new StreamChunk.BlockStart(0, "tool-call"), new StreamChunk.ToolCallDelta(0, call.id(), call.name(), args),
                new StreamChunk.BlockEnd(0, call), new StreamChunk.Finish(new FinishReason.ToolCalls()));
    }

    @Test void spawnAndForkValidateRetryAndDeliverStructuredValues() throws Exception {
        for (boolean fork : List.of(false, true)) {
            var base = new SubagentServiceTest();
            try (var f = base.new Fixture()) {
                f.handle.agent().runTurn(user("earlier discussion"), new CancellationSource().token());
                var contract = schema(); var started = new AtomicBoolean(); var taskId = new AtomicReference<String>();
                var childCalls = new AtomicInteger();
                f.main = (request, token) -> {
                    if (started.compareAndSet(false, true)) {
                        var view = fork ? f.service.fork(f.id, "correctness", "analyze", contract) : f.service.spawn(f.id, "correctness", "analyze", contract);
                        taskId.set(view.taskId());
                    }
                    return stream(answer("parent"));
                };
                f.child = (request, token) -> {
                    assertTrue(request.tools().stream().anyMatch(t -> t.name().equals("structured_output") && t.parameters().equals(contract)));
                    if (childCalls.incrementAndGet() == 1) return stream(capture("{\"correct\":\"false\",\"issues\":[]}"));
                    assertTrue(text(request).contains("INVALID_TOOL_ARGUMENTS"));
                    return stream(capture("{\"correct\":false,\"issues\":[\"empty input\"]}"));
                };
                assertInstanceOf(TurnEndReason.Completed.class, f.run()); assertEquals(2, childCalls.get());
                var results = f.log.events().stream().map(SessionEvent::data).filter(d -> d instanceof SessionEventData.SubagentStructuredResult)
                        .map(d -> (SessionEventData.SubagentStructuredResult) d).toList();
                assertEquals(1, results.size()); assertEquals(taskId.get(), results.get(0).taskId());
                assertFalse(results.get(0).value().get("correct").asBoolean());
                assertTrue(f.log.deriveMessages().toString().contains("empty input"));
                assertEquals(1, f.store.data.values().stream().flatMap(Collection::stream)
                        .filter(e -> e.data() instanceof SessionEventData.SubagentStructuredResult).count());
            }
        }
    }

    @Test void plainFinishWithoutCaptureIsFailedNotSuccessfulJsonText() throws Exception {
        var base = new SubagentServiceTest();
        try (var f = base.new Fixture()) {
            var contract = schema(); var once = new AtomicBoolean();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) f.service.spawn(f.id, "correctness", "check", contract);
                return stream(answer("parent"));
            };
            f.child = (request, token) -> stream(answer("{\"correct\":true,\"issues\":[]}"));
            f.run();
            assertTrue(f.log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.SubagentState s
                    && s.status().equals("failed") && "STRUCTURED_OUTPUT_MISSING".equals(s.errorCode())));
            assertFalse(f.log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.SubagentStructuredResult));
        }
    }

    @Test void persistedResultRestoresButOutputContractDoesNotLeakIntoNextActivation() throws Exception {
        var base = new SubagentServiceTest();
        try (var f = base.new Fixture()) {
            var contract = schema(); var once = new AtomicBoolean(); var id = new AtomicReference<String>();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) id.set(f.service.spawn(f.id, "correctness", "check", contract).taskId());
                return stream(answer("parent"));
            };
            f.child = (request, token) -> stream(capture("{\"correct\":true,\"issues\":[]}"));
            f.run(); f.handle.close();
            var restored = SessionLog.restore(f.id, f.log.events()); f.handle = f.create(restored); once.set(false);
            var resumed = new AtomicBoolean();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    var view = f.service.list(f.id).get(0);
                    assertTrue(view.structured().get("correct").asBoolean());
                    ((com.fasterxml.jackson.databind.node.ObjectNode) view.structured()).put("correct", false);
                    assertTrue(f.service.list(f.id).get(0).structured().get("correct").asBoolean());
                    f.service.send(f.id, id.get(), "plain follow-up");
                }
                return stream(answer("parent"));
            };
            f.child = (request, token) -> {
                resumed.set(true);
                assertTrue(request.tools().stream().noneMatch(t -> t.name().equals("structured_output")));
                assertTrue(text(request).contains("本次继续执行不要求结构化结果"));
                return stream(answer("PLAIN_FOLLOWUP"));
            };
            f.run(); assertTrue(resumed.get()); once.set(false);
            f.main = (request, token) -> {
                var view = f.service.list(f.id).get(0);
                assertEquals("completed", view.status()); assertNull(view.structured()); assertEquals("PLAIN_FOLLOWUP", view.result());
                return stream(answer("parent"));
            };
            f.run();
        }
    }

    @Test void concurrentChildrenHaveDifferentSchemasAndCapturedResults() throws Exception {
        var base = new SubagentServiceTest();
        try (var f = base.new Fixture()) {
            var first = json.readTree("{\"type\":\"object\",\"properties\":{\"a\":{\"type\":\"integer\"}},\"required\":[\"a\"],\"additionalProperties\":false}");
            var second = json.readTree("{\"type\":\"object\",\"properties\":{\"b\":{\"type\":\"boolean\"}},\"required\":[\"b\"],\"additionalProperties\":false}");
            var once = new AtomicBoolean(); var calls = new AtomicInteger();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    f.service.spawn(f.id, "correctness", "first", first);
                    f.service.fork(f.id, "complexity", "second", second);
                }
                return stream(answer("parent"));
            };
            f.child = (request, token) -> {
                calls.incrementAndGet();
                var tool = request.tools().stream().filter(t -> t.name().equals("structured_output")).findFirst().orElseThrow();
                return stream(capture(tool.parameters().path("properties").has("a") ? "{\"a\":7}" : "{\"b\":true}"));
            };
            f.run(); assertEquals(2, calls.get());
            var values = f.log.events().stream().map(SessionEvent::data).filter(d -> d instanceof SessionEventData.SubagentStructuredResult)
                    .map(d -> ((SessionEventData.SubagentStructuredResult) d).value()).toList();
            assertEquals(2, values.size()); assertTrue(values.stream().anyMatch(v -> v.path("a").asInt() == 7));
            assertTrue(values.stream().anyMatch(v -> v.path("b").asBoolean()));
        }
    }
}
