package com.gode.domain.agent.service.runtime.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.context.*;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.agent.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.builtin.EchoToolPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.ReactLoopPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.BasicCompactionPlugin;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class AgentPluginLifecycleTest {
    final ObjectMapper json = new ObjectMapper();
    final InMemoryToolRegistry tools = new InMemoryToolRegistry();
    final ModelContextRegistry contexts = new ModelContextRegistry();
    final AgentRegistry agents = new AgentRegistry();
    final PluginManager plugins = new PluginManager(tools, new ToolExecutionListenerRegistry(),
            new ToolInterceptorRegistry(), contexts, agents);
    final AgentOptions options = new AgentOptions("test", "test", null, null, 128, List.of(), 8);
    final Message.User user = new Message.User("user-message", List.of(new TextBlock("hello")), new MessageSource.User());
    final ILlmRuntimePort unusedModel = (request, cancellation) -> { throw new AssertionError("Unexpected model call"); };

    AgentCreation creation(SessionLog session, ILlmRuntimePort model) {
        return new AgentCreation("agent", "user", session, options, model, new DefaultToolRuntime(tools, json), null, contexts);
    }
    AgentCreation creation(String id) { return creation(new SessionLog(id), unusedModel); }
    HarnessPlugin plugin(String id, Set<String> dependencies, Consumer<PluginContext> setup) {
        return new HarnessPlugin() {
            public String id() { return id; }
            public Set<String> dependencies() { return dependencies; }
            public void apply(PluginContext context) { setup.accept(context); }
        };
    }
    HarnessPlugin factoryPlugin(String id, AgentFactory factory) {
        return plugin(id, Set.of(), ctx -> ctx.registerAgentFactory(factory));
    }
    static void await(CountDownLatch latch) {
        try { assertTrue(latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new AssertionError(failure); }
    }

    @Test void requiresFactoryAndAllowsReplacingExecutionFlow() throws Exception {
        var request = creation("same-history");
        assertThrows(IllegalStateException.class, () -> agents.create(request));
        plugins.start(factoryPlugin("first-loop", ignored -> (input, token, listener) -> new TurnEndReason.Completed()));
        var original = agents.create(request);
        assertInstanceOf(TurnEndReason.Completed.class, original.agent().runTurn(user, new CancellationSource().token()));
        plugins.stop("first-loop");
        assertThrows(IllegalStateException.class, () -> original.agent().runTurn(user, new CancellationSource().token()));
        plugins.start(factoryPlugin("second-loop", ignored -> (input, token, listener) -> new TurnEndReason.Blocked()));
        try (var replacement = agents.create(request)) {
            assertSame(request.session(), replacement.session());
            assertInstanceOf(TurnEndReason.Blocked.class, replacement.agent().runTurn(user, new CancellationSource().token()));
        }
        plugins.close();
    }

    @Test void rejectsDuplicateFactoryWithoutRemovingOriginal() throws Exception {
        plugins.start(factoryPlugin("first", ignored -> (input, token, listener) -> new TurnEndReason.Completed()));
        assertThrows(IllegalStateException.class, () -> plugins.start(factoryPlugin("duplicate",
                ignored -> { throw new AssertionError(); })));
        assertEquals(List.of("first"), plugins.installed());
        try (var handle = agents.create(creation("still-works"))) {
            assertInstanceOf(TurnEndReason.Completed.class, handle.agent().runTurn(user, new CancellationSource().token()));
        }
        plugins.close();
    }

    @Test void checksDependenciesAndCleansUpInReverseOrder() throws Exception {
        var order = new ArrayList<String>();
        var dependent = plugin("loop", Set.of("policy"), ctx -> ctx.onDispose(() -> order.add("loop")));
        assertThrows(IllegalStateException.class, () -> plugins.start(dependent));
        plugins.start(plugin("policy", Set.of(), ctx -> ctx.onDispose(() -> order.add("policy"))));
        plugins.start(dependent);
        assertThrows(IllegalStateException.class, () -> plugins.stop("policy"));
        plugins.close();
        plugins.close();
        assertEquals(List.of("loop", "policy"), order);
        assertThrows(IllegalStateException.class, () -> plugins.start(dependent));
    }

    @Test void failedSetupRollsBackToolsFactoryAndEffects() throws Exception {
        var cleanups = new AtomicInteger();
        assertThrows(IllegalArgumentException.class, () -> plugins.start(plugin("broken", Set.of(), ctx -> {
            new EchoToolPlugin(json).apply(ctx);
            ctx.onDispose(cleanups::incrementAndGet);
            ctx.registerAgentFactory(ignored -> (input, token, listener) -> new TurnEndReason.Completed());
            throw new IllegalArgumentException("setup failed");
        })));
        assertTrue(tools.lookup("echo").isEmpty());
        assertTrue(plugins.installed().isEmpty());
        assertEquals(1, cleanups.get());
        assertThrows(IllegalStateException.class, () -> agents.create(creation("failed")));
        plugins.start(new BasicCompactionPlugin(json));
        plugins.start(new com.gode.domain.agent.service.runtime.plugin.builtin.NoopTelemetryPlugin());
        plugins.start(new ReactLoopPlugin());
        plugins.close();
    }

    @Test void doesNotPublishFactoryUntilEntirePluginSetupSucceeds() throws Exception {
        var closed = new AtomicInteger();
        plugins.start(plugin("staged-loop", Set.of(), ctx -> {
            ctx.registerAgentFactory(ignored -> new AgentDriver() {
                public TurnEndReason runTurn(Message.User input, CancellationToken token, AgentListener listener) {
                    return new TurnEndReason.Completed();
                }
                public void close() { closed.incrementAndGet(); }
            });
            assertThrows(IllegalStateException.class, () -> agents.create(creation("too-early")));
        }));
        var handle = agents.create(creation("published"));
        handle.close();
        assertEquals(1, closed.get());
        plugins.close();
    }

    @Test void rejectsBlockingTeardownReentryFromDriverCleanup() throws Exception {
        var ref = new AtomicReference<AgentHandle>();
        plugins.start(factoryPlugin("loop", ignored -> new AgentDriver() {
            public TurnEndReason runTurn(Message.User input, CancellationToken token, AgentListener listener) {
                return new TurnEndReason.Completed();
            }
            public void close() {
                assertThrows(IllegalStateException.class, () -> ref.get().close());
                assertThrows(IllegalStateException.class, () -> plugins.stop("loop"));
            }
        }));
        var handle = agents.create(creation("cleanup-reentry")); ref.set(handle);
        handle.close();
        plugins.close();
    }

    @Test void stopCancelsAllAgentsAndDrainsBeforeReleasingPluginResources() throws Exception {
        var entered = new CountDownLatch(2);
        var cancelled = new CountDownLatch(2);
        var settle = new CountDownLatch(1);
        var driverClosed = new AtomicInteger();
        var resourcesClosed = new AtomicBoolean();
        plugins.start(plugin("blocking-loop", Set.of(), ctx -> {
            ctx.registerAgentFactory(ignored -> new AgentDriver() {
                public TurnEndReason runTurn(Message.User input, CancellationToken token, AgentListener listener) {
                    try (var registration = token.onCancel(cancelled::countDown)) {
                        entered.countDown();
                        await(settle);
                        assertTrue(token.isCancelled());
                        assertFalse(resourcesClosed.get());
                        return new TurnEndReason.Completed();
                    }
                }
                public void close() { driverClosed.incrementAndGet(); }
            });
            // Even registered after the factory, shared resources must outlive all Agents.
            ctx.onDispose(() -> resourcesClosed.set(true));
        }));
        var first = agents.create(creation("one"));
        var second = agents.create(creation("two"));
        var execution1 = CompletableFuture.runAsync(() -> first.agent().runTurn(user, new CancellationSource().token()));
        var execution2 = CompletableFuture.runAsync(() -> second.agent().runTurn(user, new CancellationSource().token()));
        await(entered);
        var stopping = CompletableFuture.runAsync(() -> plugins.stop("blocking-loop"));
        await(cancelled);
        try {
            assertFalse(stopping.isDone());
            assertFalse(resourcesClosed.get());
            assertThrows(IllegalStateException.class, () -> agents.create(creation("late")));
            assertThrows(IllegalStateException.class, () -> agents.registerFactory(ignored -> null));
            assertThrows(IllegalStateException.class, () -> plugins.start(plugin("blocking-loop", Set.of(), ctx -> {})));
        } finally { settle.countDown(); }
        CompletableFuture.allOf(execution1, execution2, stopping).get(5, TimeUnit.SECONDS);
        assertEquals(2, driverClosed.get());
        assertTrue(resourcesClosed.get());
        first.close(); second.close();
        assertEquals(2, driverClosed.get());
        plugins.close();
    }

    @Test void callerCancellationIsPerTurnAndSameSessionCannotRunThroughTwoHandles() throws Exception {
        var entered = new CountDownLatch(1);
        var settle = new CountDownLatch(1);
        var calls = new AtomicInteger();
        plugins.start(factoryPlugin("loop", ignored -> (input, token, listener) -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown(); await(settle);
                assertTrue(token.isCancelled());
            } else assertFalse(token.isCancelled());
            return new TurnEndReason.Completed();
        }));
        var request = creation("shared");
        var first = agents.create(request);
        var alias = agents.create(request);
        var caller = new CancellationSource();
        var running = CompletableFuture.runAsync(() -> first.agent().runTurn(user, caller.token()));
        await(entered);
        try {
            assertThrows(IllegalStateException.class, () -> alias.agent().runTurn(user, new CancellationSource().token()));
            caller.cancel();
        } finally { settle.countDown(); }
        running.get(5, TimeUnit.SECONDS);
        alias.agent().runTurn(user, new CancellationSource().token());
        assertEquals(2, calls.get());
        plugins.close();
    }

    @Test void disposalFromCallbackDoesNotDeadlockAndPreventsFutureTurns() throws Exception {
        var ref = new AtomicReference<AgentHandle>();
        var closed = new AtomicBoolean();
        plugins.start(factoryPlugin("loop", ignored -> new AgentDriver() {
            public TurnEndReason runTurn(Message.User input, CancellationToken token, AgentListener listener) {
                assertThrows(IllegalStateException.class, () -> plugins.stop("loop"));
                assertThrows(IllegalStateException.class, () -> ref.get().close());
                var disposal = ref.get().dispose();
                assertFalse(disposal.toCompletableFuture().isDone());
                assertTrue(token.isCancelled());
                assertFalse(closed.get());
                return new TurnEndReason.Completed();
            }
            public void close() { closed.set(true); }
        }));
        var handle = agents.create(creation("self-dispose")); ref.set(handle);
        handle.agent().runTurn(user, new CancellationSource().token());
        handle.close();
        assertTrue(closed.get());
        assertThrows(IllegalStateException.class, () -> handle.agent().runTurn(user, new CancellationSource().token()));
        plugins.close();
    }

    @Test void concurrentStopWaitsForStartupAndRejectsDependentPublication() throws Exception {
        var entered = new CountDownLatch(1);
        var settle = new CountDownLatch(1);
        var cleaned = new AtomicInteger();
        var starting = CompletableFuture.runAsync(() -> assertThrows(IllegalStateException.class,
                () -> plugins.start(plugin("slow", Set.of(), ctx -> {
                    ctx.onDispose(cleaned::incrementAndGet);
                    entered.countDown(); await(settle);
                }))));
        await(entered);
        assertThrows(IllegalStateException.class, () -> plugins.start(plugin("dependent", Set.of("slow"), ctx -> {})));
        var stopping = CompletableFuture.runAsync(() -> plugins.stop("slow"));
        // Observe the stopping state through the public API rather than timing a sleep.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (plugins.state("slow").orElse(null) != PluginManager.State.STOPPING && System.nanoTime() < deadline)
            Thread.yield();
        try { assertEquals(PluginManager.State.STOPPING, plugins.state("slow").orElseThrow()); }
        finally { settle.countDown(); }
        CompletableFuture.allOf(starting, stopping).get(5, TimeUnit.SECONDS);
        assertEquals(1, cleaned.get());
        plugins.close();
    }

    @Test void cleanupFailureDoesNotSkipOtherEffectsOrPlugins() throws Exception {
        var closed = new ArrayList<String>();
        plugins.start(plugin("first", Set.of(), ctx -> ctx.onDispose(() -> closed.add("first"))));
        plugins.start(plugin("broken", Set.of("first"), ctx -> {
            ctx.onDispose(() -> closed.add("broken"));
            ctx.onDispose(() -> { throw new IllegalStateException("cleanup failure"); });
        }));
        assertThrows(IllegalStateException.class, plugins::close);
        assertEquals(List.of("broken", "first"), closed);
        assertTrue(plugins.installed().isEmpty());
    }

    static Flow.Publisher<StreamChunk> stream(List<StreamChunk> chunks) {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            boolean done;
            public void request(long count) {
                if (done) return;
                done = true;
                chunks.forEach(subscriber::onNext);
                subscriber.onComplete();
            }
            public void cancel() { done = true; }
        });
    }

    @Test void reactPluginRunsToolsAndResumesTheSameDurableHistory() throws Exception {
        plugins.start(new EchoToolPlugin(json));
        plugins.start(new BasicCompactionPlugin(json));
        plugins.start(new com.gode.domain.agent.service.runtime.plugin.builtin.NoopTelemetryPlugin());
        plugins.start(new ReactLoopPlugin(Set.of("tool-echo")));
        var requests = new ArrayList<GenerateOptions>();
        ILlmRuntimePort model = (request, cancellation) -> {
            requests.add(request);
            if (requests.size() == 1) return stream(List.of(
                    new StreamChunk.BlockStart(0, "tool-call"),
                    new StreamChunk.ToolCallDelta(0, "call-1", "echo", "{\"text\":\"hello\"}"),
                    new StreamChunk.BlockEnd(0, new ToolCallBlock("call-1", "echo", "{\"text\":\"hello\"}")),
                    new StreamChunk.Finish(new FinishReason.ToolCalls())));
            return stream(List.of(new StreamChunk.BlockStart(0, "text"), new StreamChunk.TextDelta(0, "OK"),
                    new StreamChunk.BlockEnd(0, new TextBlock("OK")), new StreamChunk.Finish(new FinishReason.Stop())));
        };
        var session = new SessionLog("react-history");
        try (var handle = agents.create(creation(session, model))) {
            assertInstanceOf(TurnEndReason.Completed.class, handle.agent().runTurn(user, new CancellationSource().token()));
        }
        assertEquals(2, requests.size());
        assertTrue(session.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.ToolResult));
        assertTrue(requests.get(1).messages().stream().anyMatch(m -> m instanceof Message.ToolResult));
        var restored = SessionLog.restore(session.sessionId(), session.events());
        try (var handle = agents.create(creation(restored, model))) {
            handle.agent().runTurn(user, new CancellationSource().token());
        }
        var starts = restored.events().stream().map(SessionEvent::data).filter(d -> d instanceof SessionEventData.TurnStart)
                .map(d -> ((SessionEventData.TurnStart) d).turn()).toList();
        assertEquals(List.of(1L, 2L), starts);
        plugins.close();
    }

    @Test void loopUsesCompactionCapabilitySuppliedByAnAlternativePlugin() throws Exception {
        var services = new HarnessServices();
        var selected = new AtomicInteger();
        try (var manager = new PluginManager(tools, new ToolExecutionListenerRegistry(), new ToolInterceptorRegistry(), contexts, agents, services)) {
            manager.start(plugin("alternative-compaction", Set.of(), ctx -> ctx.provide(RuntimeServices.COMPACTION,
                    (model, sessionId, provider, modelName, maxTokens) -> new IContextCompaction() {
                        public CompletionStage<CompactionResult> compactIfNeeded(SessionLog session, List<ToolSchema> schemas,
                                CompactionBudget budget, CancellationToken cancellation) {
                            selected.incrementAndGet();
                            return CompletableFuture.completedFuture(new CompactionResult.Skipped(
                                    new TokenMeasurement(session.size(), 0, List.of()), CompactionResult.SkipReason.BELOW_THRESHOLD));
                        }
                        public CompletionStage<OverflowRecoveryResult> recoverOverflow(SessionLog session, List<ToolSchema> schemas,
                                CancellationToken cancellation) { throw new AssertionError("Unexpected overflow"); }
                    })));
            manager.start(new com.gode.domain.agent.service.runtime.plugin.builtin.NoopTelemetryPlugin());
            manager.start(new ReactLoopPlugin());
            var compaction = new AutomaticCompactionOptions(new CompactionBudget(8192, 128, 0, 0.8, 512), 128);
            ILlmRuntimePort model = (request, cancellation) -> stream(List.of(new StreamChunk.BlockStart(0, "text"),
                    new StreamChunk.TextDelta(0, "OK"), new StreamChunk.BlockEnd(0, new TextBlock("OK")),
                    new StreamChunk.Finish(new FinishReason.Stop())));
            var basic = creation(new SessionLog("alternative"), model);
            try (var handle = agents.create(new AgentCreation(basic.agentId(), basic.userId(), basic.session(), basic.options(),
                    basic.llm(), basic.tools(), compaction, basic.modelContexts()))) {
                assertInstanceOf(TurnEndReason.Completed.class, handle.agent().runTurn(user, new CancellationSource().token()));
            }
            assertEquals(1, selected.get());
            assertThrows(IllegalStateException.class, () -> manager.stop("alternative-compaction"));
        }
    }
}
