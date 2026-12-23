package com.gode.infrastructure.adapter.telemetry;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.model.valobj.tool.intercept.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.telemetry.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.*;
import com.gode.domain.agent.service.runtime.tool.schedule.ToolCallScheduler;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.gode.infrastructure.adapter.telemetry.RuntimeTelemetryTest.*;

/** 用门闩控制异步阶段，检查埋点边界、父级和回退行为，而不是依赖模型或睡眠。 */
@Timeout(15)
class ToolStageTelemetryTest {
    final ObjectMapper json = new ObjectMapper();

    static ToolExecutionResult ok() { return ToolExecutionResult.success(List.of(new TextBlock(SECRET))); }
    static ToolCallBlock call(String id, String name) { return new ToolCallBlock(id, name, "{}"); }
    static List<SpanData> phase(Fixture f, String name, String phase) {
        return f.all(name).stream().filter(s -> phase.equals(attr(s, "gode.tool.phase"))).toList();
    }
    static List<SpanData> waits(Fixture f, String reason) {
        return f.all("tool.queue").stream().filter(s -> reason.equals(attr(s, "gode.tool.wait.reason"))).toList();
    }
    static void awaitWaiting(Fixture f, String reason) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            boolean active = f.metrics.collectAllMetrics().stream().filter(m -> m.getName().equals("gode.runtime.active"))
                    .flatMap(m -> m.getLongSumData().getPoints().stream())
                    .anyMatch(p -> reason.equals(p.getAttributes().get(AttributeKey.stringKey("gode.tool.wait.reason"))) && p.getValue() > 0);
            if (active) return;
            Thread.sleep(1);
        }
        fail("wait stage was not entered: " + reason);
    }

    RuntimeTool tool(String name, boolean parallel, BiFunction<String, CancellationToken, CompletionStage<ToolExecutionResult>> body) {
        return new RuntimeTool() {
            public ToolSchema schema() { return new ToolSchema(name, name, json.createObjectNode().put("type", "object")); }
            public boolean isAvailable(ToolExecutionContext context) { return true; }
            public void validateArguments(JsonNode args) {
                if (args.has("invalid")) throw new IllegalArgumentException(SECRET);
            }
            public boolean isConcurrencySafe(JsonNode args) { return parallel; }
            public CompletionStage<ToolExecutionResult> execute(String id, JsonNode args, ToolExecutionContext context, CancellationToken token) {
                // 子 Agent 关联仍拿到 step，而不是工具内部阶段。
                assertNotSame(context.observation(), context.toolObservation());
                return body.apply(id, token);
            }
        };
    }

    final class Harness implements AutoCloseable {
        final Fixture f = new Fixture();
        final InMemoryToolRegistry registry = new InMemoryToolRegistry();
        final ToolInterceptorRegistry hooks = new ToolInterceptorRegistry();
        final ToolExecutionListenerRegistry listeners = new ToolExecutionListenerRegistry();
        final Map<String, IRuntimeTelemetry.Operation> invocations = new ConcurrentHashMap<>();
        final IRuntimeTelemetry.Operation turn = f.telemetry.start(IRuntimeTelemetry.Kind.TURN, IRuntimeTelemetry.NONE, Map.of("session.id", "stages"));
        final IRuntimeTelemetry.Operation step = f.telemetry.start(IRuntimeTelemetry.Kind.STEP, turn, Map.of());
        final ToolExecutionContext context = new ToolExecutionContext("agent", "user", "stages", 1, 1, step);

        ToolCallScheduler.Batch run(List<ToolCallBlock> calls, CancellationToken cancellation, int parallel) {
            var runtime = new DefaultToolRuntime(registry, json, listeners, hooks);
            var observed = new TelemetryToolRuntime(runtime, f.telemetry, id -> invocations.getOrDefault(id, step));
            try {
                return new ToolCallScheduler(observed, parallel).execute(calls, context, cancellation, new ToolCallScheduler.Events() {
                    public void onCall(ToolCallBlock call) {
                        invocations.put(call.id(), f.telemetry.start(IRuntimeTelemetry.Kind.TOOL, step,
                                Map.of("tool.name", call.name(), "tool.call.id", call.id())));
                    }
                    public IRuntimeTelemetry.Operation observation(ToolCallBlock call) { return invocations.getOrDefault(call.id(), step); }
                    public void onStarted(ToolCallBlock call) {}
                    public void onResult(ToolCallBlock call, ToolExecutionResult result) {
                        TelemetryToolRuntime.finishTool(invocations.get(call.id()), result);
                    }
                });
            } finally {
                invocations.values().forEach(o -> o.finish("error", "INCOMPLETE"));
                step.finish("success", null); turn.finish("success", null);
            }
        }
        void assertClean() {
            f.balanced();
            assertFalse(f.spans.getFinishedSpanItems().toString().contains(SECRET));
            for (var metric : f.metrics.collectAllMetrics()) {
                if (metric.getName().equals("gode.runtime.operations")) {
                    for (var point : metric.getLongSumData().getPoints()) {
                        var attrs = point.getAttributes();
                        assertNull(attrs.get(AttributeKey.stringKey("tool.call.id")));
                        assertNull(attrs.get(AttributeKey.stringKey("gode.tool.interceptor")));
                        assertNull(attrs.get(AttributeKey.stringKey("gode.tool.listener")));
                    }
                }
            }
        }
        public void close() { step.finish("success", null); turn.finish("success", null); f.close(); }
    }

    @Test void successfulStagesHaveCallParentsAndDoNotDuplicateToolCounts() {
        try (var h = new Harness()) {
            h.registry.register(tool("read", true, (id, token) -> CompletableFuture.completedFuture(ok())));
            h.hooks.register(new ToolExecutionInterceptor() {});
            h.hooks.register(new ToolExecutionInterceptor() {});
            h.listeners.register(new ToolExecutionListener() {});
            var batch = h.run(List.of(call("A", "read")), new CancellationSource().token(), 2);
            assertNull(batch.failure()); assertFalse(batch.results().get(0).isError());
            assertEquals(1, phase(h.f, "tool.validate", "prepare").size());
            assertEquals(2, phase(h.f, "tool.validate", "classification").size());
            assertEquals(2, h.f.all("tool.classify").size());
            assertEquals(2, phase(h.f, "tool.interceptor", "before").size());
            assertEquals(2, phase(h.f, "tool.interceptor", "after").size());
            assertEquals(2, phase(h.f, "tool.interceptor", "retain").size());
            assertEquals(2, h.f.all("tool.listener").size());
            var invoke = h.f.one("tool.invoke");
            for (String name : List.of("tool.prepare", "tool.dispatch", "tool.complete", "tool.interceptor", "tool.listener")) {
                for (var span : h.f.all(name)) {
                    assertEquals(invoke.getSpanId(), span.getParentSpanId());
                    assertEquals(invoke.getTraceId(), span.getTraceId());
                    assertEquals("A", attr(span, "tool.call.id"));
                    assertEquals("success", attr(span, "gode.outcome"));
                }
            }
            long count = h.f.metrics.collectAllMetrics().stream().filter(m -> m.getName().equals("gode.runtime.operations"))
                    .flatMap(m -> m.getLongSumData().getPoints().stream())
                    .filter(p -> "tool.invoke".equals(p.getAttributes().get(AttributeKey.stringKey("gode.operation"))))
                    .mapToLong(p -> p.getValue()).sum();
            assertEquals(1, count);
            h.assertClean();
        }
    }

    @Test void asynchronousBeforeAndAfterAreMeasuredUntilTheirFuturesSettle() throws Exception {
        try (var h = new Harness()) {
            var enteredBefore = new CountDownLatch(1); var enteredAfter = new CountDownLatch(1);
            var before = new CompletableFuture<PreToolDecision>(); var after = new CompletableFuture<PostToolDecision>();
            h.registry.register(tool("read", true, (id, token) -> CompletableFuture.completedFuture(ok())));
            h.hooks.register(new ToolExecutionInterceptor() {
                public CompletionStage<PreToolDecision> before(ToolInvocation i) { enteredBefore.countDown(); return before; }
                public CompletionStage<PostToolDecision> after(ToolInvocation i, ToolExecutionResult r) { enteredAfter.countDown(); return after; }
            });
            var executor = Executors.newSingleThreadExecutor();
            try {
                var task = executor.submit(() -> h.run(List.of(call("A", "read")), new CancellationSource().token(), 2));
                assertTrue(enteredBefore.await(5, TimeUnit.SECONDS));
                assertTrue(phase(h.f, "tool.interceptor", "before").isEmpty());
                assertTrue(h.f.all("tool.prepare").isEmpty());
                before.complete(PreToolDecision.allow());
                assertTrue(enteredAfter.await(5, TimeUnit.SECONDS));
                assertEquals(1, phase(h.f, "tool.interceptor", "before").size());
                assertTrue(phase(h.f, "tool.interceptor", "after").isEmpty());
                assertTrue(h.f.all("tool.complete").isEmpty());
                after.complete(PostToolDecision.accept());
                assertNull(task.get(5, TimeUnit.SECONDS).failure());
                // 用 Future 的完成顺序断言生命周期，不比较墙上时钟与 OTel 锚定时钟。
                assertEquals(1, phase(h.f, "tool.interceptor", "after").size());
            } finally { before.complete(PreToolDecision.allow()); after.complete(PostToolDecision.accept()); executor.shutdownNow(); }
            h.assertClean();
        }
    }

    @Test void invalidArgumentsShortCircuitBeforeInterceptorsAndDispatch() {
        try (var h = new Harness()) {
            h.registry.register(tool("read", true, (id, token) -> { fail("must not dispatch"); return null; }));
            h.hooks.register(new ToolExecutionInterceptor() {});
            var batch = h.run(List.of(new ToolCallBlock("A", "read", "{\"invalid\":true}")), new CancellationSource().token(), 2);
            assertEquals("INVALID_TOOL_ARGUMENTS", batch.results().get(0).errorCode());
            assertTrue(h.f.all("tool.dispatch").isEmpty()); assertTrue(h.f.all("tool.interceptor").isEmpty());
            assertEquals("error", attr(phase(h.f, "tool.validate", "prepare").get(0), "gode.outcome"));
            h.assertClean();
        }
    }

    @Test void denialIsBlockedAndDoesNotCreateDispatchSpan() {
        try (var h = new Harness()) {
            h.registry.register(tool("read", true, (id, token) -> { fail("must not dispatch"); return null; }));
            h.hooks.register(new ToolExecutionInterceptor() {
                public CompletionStage<PreToolDecision> before(ToolInvocation i) { return CompletableFuture.completedFuture(PreToolDecision.deny(SECRET)); }
            });
            var batch = h.run(List.of(call("A", "read")), new CancellationSource().token(), 2);
            assertEquals("TOOL_EXECUTION_DENIED", batch.results().get(0).errorCode());
            var before = phase(h.f, "tool.interceptor", "before").get(0);
            assertEquals("blocked", attr(before, "gode.outcome")); assertEquals("deny", attr(before, "gode.tool.decision"));
            assertEquals(StatusCode.UNSET, before.getStatus().getStatusCode());
            assertEquals("blocked", attr(h.f.one("tool.invoke"), "gode.outcome"));
            assertTrue(h.f.all("tool.dispatch").isEmpty());
            h.assertClean();
        }
    }

    @Test void failingRetentionIsVisibleButPreservesSuccessfulBodyAndOriginalContent() {
        try (var h = new Harness()) {
            h.registry.register(tool("read", true, (id, token) -> CompletableFuture.completedFuture(ok())));
            h.hooks.register(new ToolExecutionInterceptor() {
                public CompletionStage<List<ContentBlock>> retain(ToolInvocation i, ToolExecutionResult r) {
                    return CompletableFuture.failedFuture(new IllegalStateException(SECRET));
                }
            });
            var batch = h.run(List.of(call("A", "read")), new CancellationSource().token(), 2);
            assertFalse(batch.results().get(0).isError()); assertEquals(ok().content(), batch.results().get(0).content());
            assertEquals("error", attr(phase(h.f, "tool.interceptor", "retain").get(0), "gode.outcome"));
            assertEquals("success", attr(h.f.one("tool.invoke"), "gode.outcome"));
            h.assertClean();
        }
    }

    @Test void failingListenerIsVisibleButCannotFailTool() {
        try (var h = new Harness()) {
            h.registry.register(tool("read", true, (id, token) -> CompletableFuture.completedFuture(ok())));
            h.listeners.register(new ToolExecutionListener() {
                public void onStarted(ToolCallBlock call, ToolExecutionContext context) { throw new IllegalStateException(SECRET); }
            });
            var batch = h.run(List.of(call("A", "read")), new CancellationSource().token(), 2);
            assertFalse(batch.results().get(0).isError());
            assertEquals("error", attr(phase(h.f, "tool.listener", "started").get(0), "gode.outcome"));
            assertEquals("success", attr(h.f.one("tool.invoke"), "gode.outcome"));
            h.assertClean();
        }
    }

    @Test void parallelCompletionWaitIsSeparateFromWorkerQueueAndResultsKeepModelOrder() throws Exception {
        try (var h = new Harness()) {
            var entered = new CountDownLatch(2); var secondComplete = new CountDownLatch(1);
            var first = new CompletableFuture<ToolExecutionResult>(); var second = new CompletableFuture<ToolExecutionResult>();
            h.registry.register(tool("read", true, (id, token) -> {
                entered.countDown(); return id.equals("A") ? first : second;
            }));
            h.listeners.register(new ToolExecutionListener() {
                public void onCompleted(ToolCallBlock c, ToolExecutionContext x, ToolExecutionResult r) {
                    if (c.id().equals("B")) secondComplete.countDown();
                }
            });
            var executor = Executors.newSingleThreadExecutor();
            try {
                var task = executor.submit(() -> h.run(List.of(call("A", "read"), call("B", "read")), new CancellationSource().token(), 2));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                second.complete(ok());
                awaitWaiting(h.f, "ordered_commit");
                assertEquals(1, secondComplete.getCount()); // B 先完成执行体，仍不能先提交
                first.complete(ToolExecutionResult.failure("READ_FAILED", SECRET));
                var batch = task.get(5, TimeUnit.SECONDS);
                assertEquals("READ_FAILED", batch.results().get(0).errorCode()); assertFalse(batch.results().get(1).isError());
            } finally { first.complete(ok()); second.complete(ok()); executor.shutdownNow(); }
            assertEquals(2, waits(h.f, "worker").size()); assertEquals(2, waits(h.f, "ordered_commit").size());
            var b = waits(h.f, "ordered_commit").stream().filter(s -> "B".equals(attr(s, "tool.call.id"))).findFirst().orElseThrow();
            var body = h.f.all("tool.dispatch").stream().filter(s -> "B".equals(attr(s, "tool.call.id"))).findFirst().orElseThrow();
            assertTrue(b.getStartEpochNanos() >= body.getEndEpochNanos());
            assertTrue(waits(h.f, "worker").stream().allMatch(s -> "success".equals(attr(s, "gode.outcome"))));
            h.assertClean();
        }
    }

    @Test void cancelledRunningAndNotAdmittedCallsCloseAllWaitingSpans() throws Exception {
        try (var h = new Harness()) {
            var entered = new CountDownLatch(1); var source = new CancellationSource(); var invoked = new AtomicInteger();
            h.registry.register(tool("read", true, (id, token) -> {
                invoked.incrementAndGet(); var result = new CompletableFuture<ToolExecutionResult>();
                token.onCancel(() -> result.complete(ToolExecutionResult.failure("TOOL_ABORTED", SECRET)));
                entered.countDown(); return result;
            }));
            var executor = Executors.newSingleThreadExecutor();
            try {
                var task = executor.submit(() -> h.run(List.of(call("A", "read"), call("B", "read")), source.token(), 1));
                assertTrue(entered.await(5, TimeUnit.SECONDS)); source.cancel();
                var batch = task.get(5, TimeUnit.SECONDS);
                assertEquals(1, invoked.get()); assertEquals(2, batch.results().size());
            } finally { source.cancel(); executor.shutdownNow(); }
            var b = waits(h.f, "scheduler").stream().filter(s -> "B".equals(attr(s, "tool.call.id"))).findFirst().orElseThrow();
            assertEquals("cancelled", attr(b, "gode.outcome"));
            assertEquals(1, waits(h.f, "worker").size());
            h.assertClean();
        }
    }

    @Test void reclassifiedExclusiveCallRecordsBarrierWait() throws Exception {
        verifyBarrier(false);
    }

    @Test void failedBodyDuringBarrierIsErrorRatherThanUserCancellation() throws Exception {
        verifyBarrier(true);
    }

    private void verifyBarrier(boolean failed) throws Exception {
        try (var h = new Harness()) {
            var enteredA = new CountDownLatch(1); var preparedB = new CountDownLatch(1);
            var first = new CompletableFuture<ToolExecutionResult>(); var exclusiveB = new AtomicBoolean();
            h.registry.register(tool("read", true, (id, token) -> { enteredA.countDown(); return first; }));
            h.registry.register(new RuntimeTool() {
                public ToolSchema schema() { return new ToolSchema("mutable", "mutable", json.createObjectNode()); }
                public boolean isAvailable(ToolExecutionContext c) { return true; }
                public void validateArguments(JsonNode args) {}
                public boolean isConcurrencySafe(JsonNode args) { return !exclusiveB.get(); }
                public CompletionStage<ToolExecutionResult> execute(String id, JsonNode args, ToolExecutionContext c, CancellationToken token) {
                    assertTrue(first.isDone()); return CompletableFuture.completedFuture(ok());
                }
            });
            h.hooks.register(new ToolExecutionInterceptor() {
                public CompletionStage<PreToolDecision> before(ToolInvocation i) {
                    if (i.name().equals("mutable")) { exclusiveB.set(true); preparedB.countDown(); }
                    return CompletableFuture.completedFuture(PreToolDecision.allow());
                }
            });
            var executor = Executors.newSingleThreadExecutor();
            try {
                var task = executor.submit(() -> h.run(List.of(call("A", "read"), call("B", "mutable")), new CancellationSource().token(), 2));
                assertTrue(enteredA.await(5, TimeUnit.SECONDS)); assertTrue(preparedB.await(5, TimeUnit.SECONDS));
                awaitWaiting(h.f, "exclusive_barrier");
                first.complete(failed ? ToolExecutionResult.failure("TOOL_OUTCOME_UNKNOWN", SECRET) : ok());
                var batch = task.get(5, TimeUnit.SECONDS);
                if (failed) assertNotNull(batch.failure()); else assertNull(batch.failure());
            } finally { first.complete(ok()); executor.shutdownNow(); }
            assertEquals(1, waits(h.f, "exclusive_barrier").size());
            assertEquals(failed ? "error" : "success", attr(waits(h.f, "exclusive_barrier").get(0), "gode.outcome"));
            assertTrue(h.f.all("tool.classify").stream().anyMatch(s -> "exclusive".equals(attr(s, "gode.tool.concurrency"))));
            h.assertClean();
        }
    }

    @Test void brokenChildObservationCannotChangeToolResult() {
        IRuntimeTelemetry.Operation broken = new IRuntimeTelemetry.Operation() {
            public IRuntimeTelemetry.Operation child(IRuntimeTelemetry.Kind kind, Map<String, Object> attrs) { throw new IllegalStateException(SECRET); }
            public void attribute(String key, Object value) { throw new IllegalStateException(SECRET); }
            public void firstOutput() {}
            public void usage(TokenUsage usage) {}
            public void finish(String outcome, String type) { throw new IllegalStateException(SECRET); }
        };
        var registry = new InMemoryToolRegistry(); registry.register(tool("read", true, (id, token) -> CompletableFuture.completedFuture(ok())));
        var runtime = new DefaultToolRuntime(registry, json);
        var context = new ToolExecutionContext("a", "u", "s", 1, 1, IRuntimeTelemetry.NONE, broken);
        assertFalse(runtime.execute(call("A", "read"), context, new CancellationSource().token()).toCompletableFuture().join().isError());
    }

    @Test void preAndPostInterceptorFailuresRemainVisibleWithoutRetriedWrites() {
        for (boolean before : List.of(true, false)) {
            try (var h = new Harness()) {
                var executions = new AtomicInteger();
                h.registry.register(tool("read", true, (id, token) -> {
                    executions.incrementAndGet(); return CompletableFuture.completedFuture(ok());
                }));
                h.hooks.register(new ToolExecutionInterceptor() {
                    public CompletionStage<PreToolDecision> before(ToolInvocation i) {
                        if (before) throw new IllegalStateException(SECRET);
                        return CompletableFuture.completedFuture(PreToolDecision.allow());
                    }
                    public CompletionStage<PostToolDecision> after(ToolInvocation i, ToolExecutionResult r) {
                        if (before) return CompletableFuture.completedFuture(PostToolDecision.accept());
                        return CompletableFuture.failedFuture(new IllegalStateException(SECRET));
                    }
                });
                var batch = h.run(List.of(call("A", "read")), new CancellationSource().token(), 2);
                assertEquals(before ? 0 : 1, executions.get());
                assertEquals(before ? "TOOL_PRE_INTERCEPTOR_FAILED" : "TOOL_POST_INTERCEPTOR_FAILED", batch.results().get(0).errorCode());
                assertEquals("error", attr(phase(h.f, "tool.interceptor", before ? "before" : "after").get(0), "gode.outcome"));
                assertEquals(before ? 0 : 1, h.f.all("tool.dispatch").size());
                h.assertClean();
            }
        }
    }

    @Test void cancelledAsyncInterceptorClosesItsSpanAndNeverDispatches() throws Exception {
        try (var h = new Harness()) {
            var source = new CancellationSource(); var entered = new CountDownLatch(1);
            h.registry.register(tool("read", true, (id, token) -> { fail("must not dispatch"); return null; }));
            h.hooks.register(new ToolExecutionInterceptor() {
                public CompletionStage<PreToolDecision> before(ToolInvocation i) {
                    var result = new CompletableFuture<PreToolDecision>();
                    i.cancellation().onCancel(() -> result.completeExceptionally(new CancellationException(SECRET)));
                    entered.countDown(); return result;
                }
            });
            var executor = Executors.newSingleThreadExecutor();
            try {
                var task = executor.submit(() -> h.run(List.of(call("A", "read")), source.token(), 2));
                assertTrue(entered.await(5, TimeUnit.SECONDS)); source.cancel(); task.get(5, TimeUnit.SECONDS);
            } finally { source.cancel(); executor.shutdownNow(); }
            assertEquals("cancelled", attr(phase(h.f, "tool.interceptor", "before").get(0), "gode.outcome"));
            assertTrue(h.f.all("tool.dispatch").isEmpty()); h.assertClean();
        }
    }

    @Test void retentionInvalidContentFallsBackAndPostBlockDoesNotBecomeAnError() {
        for (boolean block : List.of(false, true)) {
            try (var h = new Harness()) {
                h.registry.register(tool("read", true, (id, token) -> CompletableFuture.completedFuture(ok())));
                h.hooks.register(new ToolExecutionInterceptor() {
                    public CompletionStage<PostToolDecision> after(ToolInvocation i, ToolExecutionResult r) {
                        return CompletableFuture.completedFuture(block ? PostToolDecision.block(SECRET) : PostToolDecision.accept());
                    }
                    public CompletionStage<List<ContentBlock>> retain(ToolInvocation i, ToolExecutionResult r) {
                        return CompletableFuture.completedFuture(Arrays.asList((ContentBlock) null));
                    }
                });
                var batch = h.run(List.of(call("A", "read")), new CancellationSource().token(), 2);
                assertEquals(block, batch.results().get(0).isError());
                assertEquals("error", attr(phase(h.f, "tool.interceptor", "retain").get(0), "gode.outcome"));
                var invocation = h.f.one("tool.invoke");
                assertEquals(block ? "blocked" : "success", attr(invocation, "gode.outcome"));
                assertEquals(StatusCode.UNSET, invocation.getStatus().getStatusCode());
                h.assertClean();
            }
        }
    }
}
