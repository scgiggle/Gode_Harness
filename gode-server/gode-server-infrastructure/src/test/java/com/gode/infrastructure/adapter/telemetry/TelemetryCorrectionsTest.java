package com.gode.infrastructure.adapter.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.model.valobj.tool.intercept.PreToolDecision;
import com.gode.domain.agent.service.runtime.ReactLoopAgent;
import com.gode.domain.agent.service.runtime.agent.*;
import com.gode.domain.agent.service.runtime.approval.ToolApprovalService;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.builtin.*;
import com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices;
import com.gode.domain.agent.service.runtime.scope.*;
import com.gode.domain.agent.service.runtime.session.*;
import com.gode.domain.agent.service.runtime.subagent.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.builtin.EchoTool;
import com.gode.domain.agent.service.runtime.tool.intercept.*;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;
import static com.gode.infrastructure.adapter.telemetry.RuntimeTelemetryTest.*;

@Timeout(15)
class TelemetryCorrectionsTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp;
    final ObjectMapper json = new ObjectMapper();
    final RuntimeTelemetryTest helpers = new RuntimeTelemetryTest();
    java.util.concurrent.Flow.Publisher<StreamChunk> stream(List<StreamChunk> chunks) { return helpers.stream(chunks); }
    Message.User user(String text) { return helpers.user(text); }

    List<StreamChunk> call(String name, String args) {
        var call = new ToolCallBlock(UUID.randomUUID().toString(), name, args);
        return List.of(new StreamChunk.BlockStart(0, "tool-call"),
                new StreamChunk.ToolCallDelta(0, call.id(), call.name(), call.arguments()),
                new StreamChunk.BlockEnd(0, call), new StreamChunk.Finish(new FinishReason.ToolCalls()));
    }

    @Test void rejectedApprovalIsBlockedAndDoesNotCreateAnExecutionBodySpan() {
        try (var f = new Fixture()) {
            var log = new SessionLog("approval-test");
            var bindings = new SessionRuntimeRegistry();
            var approvals = new ToolApprovalService(bindings, f.telemetry);
            bindings.bind(log, "request", event -> {
                if (event.data() instanceof SessionEventData.ApprovalRequested ask)
                    approvals.answer(log.sessionId(), "request", ask.request().id(), false);
            });
            var invoked = new AtomicInteger();
            var registry = new InMemoryToolRegistry();
            registry.register(new RuntimeTool() {
                public ToolSchema schema() { return new ToolSchema("write", "write", json.createObjectNode().put("type", "object")); }
                public boolean isAvailable(ToolExecutionContext c) { return true; }
                public void validateArguments(com.fasterxml.jackson.databind.JsonNode args) {}
                public CompletionStage<ToolExecutionResult> execute(String id, com.fasterxml.jackson.databind.JsonNode args,
                        ToolExecutionContext c, CancellationToken token) {
                    invoked.incrementAndGet(); return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of()));
                }
            });
            var hooks = new ToolInterceptorRegistry();
            hooks.register(new ToolExecutionInterceptor() {
                public CompletionStage<PreToolDecision> before(com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation call) {
                    return CompletableFuture.completedFuture(PreToolDecision.ask("confirm"));
                }
            });
            var count = new AtomicInteger();
            ILlmRuntimePort model = (request, token) -> stream(count.incrementAndGet() == 1
                    ? call("write", "{}") : helpers.answer("declined", null));
            var tools = new DefaultToolRuntime(registry, json, new ToolExecutionListenerRegistry(), hooks, approvals);
            assertInstanceOf(TurnEndReason.Completed.class, helpers.loop(log, model, tools, f).runTurn(user("write"), new CancellationSource().token()));
            assertEquals(0, invoked.get());
            assertTrue(f.all("tool.dispatch").isEmpty());
            var invocation = f.one("tool.invoke");
            assertEquals("blocked", attr(invocation, "gode.outcome"));
            assertEquals(StatusCode.UNSET, invocation.getStatus().getStatusCode());
            assertEquals("TOOL_EXECUTION_DENIED", attr(invocation, "error.type"));
            assertEquals("blocked", attr(f.one("user.wait"), "gode.outcome"));
            assertEquals("approval", attr(f.one("user.wait"), "gode.wait.kind"));
            f.balanced();
        }
    }

    @Test void firstVisibleTextIncludesEarlierToolRoundAndRolesStaySeparate() {
        try (var f = new Fixture()) {
            var registry = new InMemoryToolRegistry();
            registry.register(new EchoTool(json));
            var count = new AtomicInteger();
            ILlmRuntimePort model = (request, token) -> stream(count.incrementAndGet() == 1
                    ? call("echo", "{\"text\":\"hello\"}") : helpers.answer("visible", new TokenUsage(10, 2)));
            var loop = helpers.loop(new SessionLog("first-text"), model, new DefaultToolRuntime(registry, json), f);
            assertInstanceOf(TurnEndReason.Completed.class, loop.runTurn(user("echo"), new CancellationSource().token()));
            var turn = f.one("agent.turn");
            var models = f.all("model.request");
            assertNotNull(turn.getAttributes().get(AttributeKey.doubleKey("gode.response.first_text_seconds")));
            assertNull(models.get(0).getAttributes().get(AttributeKey.doubleKey("gode.response.first_text_seconds")));
            assertNotNull(models.get(1).getAttributes().get(AttributeKey.doubleKey("gode.response.first_text_seconds")));
            var recorded = f.metrics.collectAllMetrics().stream().filter(m -> m.getName().equals("gode.runtime.first_text")).findFirst().orElseThrow();
            assertTrue(recorded.getHistogramData().getPoints().stream().anyMatch(p -> "agent.turn".equals(p.getAttributes().get(AttributeKey.stringKey("gode.operation"))) && p.getCount() == 1));
            assertTrue(f.spans.getFinishedSpanItems().stream().allMatch(s -> "root".equals(attr(s, "agent.role"))));
            f.balanced();
        }
    }

    @Test void spawnForkAndResumedSendLinkToTheirOwnInitiatingTurns() throws Exception {
        try (var f = new Fixture()) {
            var registry = new InMemoryToolRegistry();
            var contexts = new ModelContextRegistry();
            var listeners = new ToolExecutionListenerRegistry();
            var hooks = new ToolInterceptorRegistry();
            var agents = new AgentRegistry();
            var root = new AgentCapabilityScope(registry, contexts, listeners, hooks);
            var plugins = new PluginManager(registry, listeners, hooks, contexts, agents);
            var parentId = UUID.randomUUID().toString();
            var store = new com.gode.infrastructure.adapter.session.JsonlSessionLogStore(temp);
            SubagentService service = null;
            AgentHandle handle = null;
            try {
                plugins.start(new HarnessPlugin() {
                    public String id() { return "test-telemetry"; }
                    public void apply(PluginContext context) { context.provide(RuntimeServices.TELEMETRY, f.telemetry); }
                });
                plugins.start(new BasicCompactionPlugin(json));
                plugins.start(new ReactLoopPlugin());
                service = new SubagentService(agents, store, new SessionRuntimeRegistry(), json,
                        IToolApprovalPort.UNAVAILABLE, SubagentProfile.defaults(), 1, 2, 8, 5000);
                root.context().register(new SubagentTool(service, json));
                root.context().register(new ForkAgentTool(service, json));
                var action = new AtomicReference<String>();
                var taskId = new AtomicReference<String>();
                var dispatched = new AtomicBoolean();
                ILlmRuntimePort model = (request, token) -> {
                    if (!request.sessionId().equals(parentId) || action.get() == null || dispatched.getAndSet(true))
                        return stream(helpers.answer("done", null));
                    var args = json.createObjectNode();
                    String name;
                    if (action.get().equals("fork")) { name = "fork_agent"; args.put("profile", "correctness").put("task", "check"); }
                    else {
                        name = "subagent"; args.put("action", action.get()).put("task", "check");
                        if (action.get().equals("spawn")) args.put("profile", "correctness");
                        else args.put("taskId", taskId.get());
                    }
                    return stream(call(name, args.toString()));
                };
                var factory = new ScopedAgentFactory(root, agents, json, IToolApprovalPort.UNAVAILABLE, service);
                var parentLog = new SessionLog(parentId);
                handle = factory.create("main", "user", parentLog, helpers.options, model, null);
                handle.agent().runTurn(user("warmup"), new CancellationSource().token());
                for (String next : List.of("spawn", "fork", "send")) {
                    action.set(next); dispatched.set(false);
                    assertInstanceOf(TurnEndReason.Completed.class, handle.agent().runTurn(user(next), new CancellationSource().token()));
                    if (next.equals("spawn")) taskId.set(parentLog.events().stream().map(SessionEvent::data)
                            .filter(SessionEventData.SubagentLinked.class::isInstance)
                            .map(SessionEventData.SubagentLinked.class::cast).findFirst().orElseThrow().taskId());
                }
                var children = f.all("agent.turn").stream().filter(s -> "subagent".equals(attr(s, "agent.role"))).toList();
                assertEquals(3, children.size());
                var initiatingTraces = new HashSet<String>();
                for (var child : children) {
                    assertEquals(parentId, attr(child, "parent.session.id"));
                    assertEquals(1, child.getLinks().size());
                    var link = child.getLinks().get(0).getSpanContext();
                    assertNotEquals(link.getTraceId(), child.getTraceId());
                    assertEquals(link.getTraceId(), attr(child, "parent.trace.id"));
                    assertTrue(f.all("agent.step").stream().anyMatch(s -> s.getSpanId().equals(link.getSpanId())));
                    initiatingTraces.add(link.getTraceId());
                }
                assertEquals(3, initiatingTraces.size()); // resumed send never inherits the original spawn Link
                assertTrue(f.all("model.request").stream().anyMatch(s -> "subagent".equals(attr(s, "agent.role"))));
                f.balanced();
            } finally {
                if (handle != null) handle.close();
                if (service != null) service.close();
                plugins.close(); root.close(); store.close();
            }
        }
    }
}
