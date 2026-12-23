package com.gode.domain.agent.service.runtime.subagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.service.runtime.agent.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.builtin.*;
import com.gode.domain.agent.service.runtime.scope.*;
import com.gode.domain.agent.service.runtime.session.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class SubagentServiceTest {
    final ObjectMapper json = new ObjectMapper();
    static List<StreamChunk> metered(String text, TokenUsage usage) {
        var chunks = new ArrayList<>(answer(text));
        chunks.add(chunks.size() - 1, new StreamChunk.Usage(usage));
        return chunks;
    }

    @Test void reportsOnlyTheNewChildActivationAndRestoresParentUsageForSpawnAndFork() throws Exception {
        for (boolean fork : List.of(false, true)) try (var f = new Fixture()) {
            f.main = (r, t) -> stream(metered("warmup", new TokenUsage(10, 2, null, 10L, null, null)));
            f.run();
            var once = new AtomicBoolean();
            var taskId = new AtomicReference<String>();
            f.child = (r, t) -> stream(metered("child", new TokenUsage(5, 1, null, 3L, null, null)));
            f.main = (r, t) -> {
                if (once.compareAndSet(false, true)) taskId.set((fork ? f.service.fork(f.id, "correctness", "check")
                        : f.service.spawn(f.id, "correctness", "check")).taskId());
                return stream(metered("main", new TokenUsage(10, 2, null, 10L, null, null)));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run());
            var receipts = f.log.events().stream().map(SessionEvent::data).filter(SessionEventData.SubagentUsage.class::isInstance)
                    .map(SessionEventData.SubagentUsage.class::cast).toList();
            assertEquals(1, receipts.size());
            assertEquals(2, receipts.get(0).turn());
            assertEquals(9, receipts.get(0).totals().totalTokens());
            assertFalse(SessionTokenUsage.read(f.log).legacyUntracked());

            f.handle.close();
            var restored = SessionLog.restore(f.id, f.log.events());
            f.handle = f.create(restored);
            once.set(false);
            f.main = (r, t) -> {
                if (once.compareAndSet(false, true)) f.service.send(f.id, taskId.get(), "continue");
                return stream(metered("main", new TokenUsage(10, 2, null, 10L, null, null)));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run());
            var resumed = restored.events().stream().map(SessionEvent::data).filter(SessionEventData.SubagentUsage.class::isInstance)
                    .map(SessionEventData.SubagentUsage.class::cast).toList();
            assertEquals(2, resumed.size());
            assertEquals(3, resumed.get(1).turn());
            assertEquals(9, resumed.get(1).totals().totalTokens());
            assertTrue(resumed.get(1).startSeq() >= resumed.get(0).endSeq());
            long parentCalls = restored.events().stream().filter(e -> e.data() instanceof SessionEventData.ModelUsage).count();
            var usage = SessionTokenUsage.read(restored);
            assertEquals(parentCalls * 22 + 18, usage.totalTokens());
            assertEquals(parentCalls + 2, usage.calls());
            assertFalse(usage.legacyUntracked());
            long roundCalls = restored.events().stream().filter(e -> e.data() instanceof SessionEventData.ModelUsage m && m.turn() == 3).count();
            assertEquals(roundCalls * 22 + 9, usage.latestTurn().totals().totalTokens());
        }
    }
    static List<StreamChunk> answer(String text) { return List.of(new StreamChunk.BlockStart(0, "text"), new StreamChunk.TextDelta(0, text),
            new StreamChunk.BlockEnd(0, new TextBlock(text)), new StreamChunk.Finish(new FinishReason.Stop())); }
    static Flow.Publisher<StreamChunk> stream(List<StreamChunk> chunks) {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            boolean sent;
            public void request(long count) { if (!sent) { sent = true; chunks.forEach(subscriber::onNext); subscriber.onComplete(); } }
            public void cancel() { sent = true; }
        });
    }
    static Message.User user(String text) { return new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(text)), new MessageSource.User()); }
    static String text(GenerateOptions request) { return request.messages().stream().flatMap(m -> m.content().stream())
            .filter(b -> b instanceof TextBlock).map(b -> ((TextBlock) b).text()).collect(java.util.stream.Collectors.joining("\n")); }

    final class Fixture implements AutoCloseable {
        final String id = UUID.randomUUID().toString();
        final MemoryStore store = new MemoryStore();
        final AgentRegistry agents = new AgentRegistry();
        final InMemoryToolRegistry tools = new InMemoryToolRegistry();
        final ModelContextRegistry prompts = new ModelContextRegistry();
        final ToolExecutionListenerRegistry listeners = new ToolExecutionListenerRegistry();
        final ToolInterceptorRegistry interceptors = new ToolInterceptorRegistry();
        final AgentCapabilityScope root = new AgentCapabilityScope(tools, prompts, listeners, interceptors);
        final PluginManager plugins = new PluginManager(tools, listeners, interceptors, prompts, agents);
        final SubagentService service;
        final ScopedAgentFactory factory;
        final SessionLog log = new SessionLog(id);
        AgentHandle handle;
        BiFunction<GenerateOptions, CancellationToken, Flow.Publisher<StreamChunk>> main = (r, t) -> stream(answer("main"));
        BiFunction<GenerateOptions, CancellationToken, Flow.Publisher<StreamChunk>> child = (r, t) -> stream(answer("child"));
        final ILlmRuntimePort model = (r, t) -> r.sessionId().equals(id) ? main.apply(r, t) : child.apply(r, t);
        Fixture() throws Exception { this(3, 5000); }
        Fixture(int concurrent, long timeout) throws Exception {
            plugins.start(new BasicCompactionPlugin(json)); plugins.start(new NoopTelemetryPlugin()); plugins.start(new ReactLoopPlugin());
            service = new SubagentService(agents, store, new SessionRuntimeRegistry(), json, IToolApprovalPort.UNAVAILABLE,
                    SubagentProfile.defaults(), 1, concurrent, 16, timeout);
            root.context().register(new SubagentTool(service, json));
            root.context().register(new ForkAgentTool(service, json));
            factory = new ScopedAgentFactory(root, agents, json, IToolApprovalPort.UNAVAILABLE, service);
            handle = create(log);
        }
        AgentHandle create(SessionLog log) { return factory.create("main", "user", log,
                new AgentOptions("fake", "fake", null, null, 128, List.of(), 8), model, null); }
        TurnEndReason run() { return handle.agent().runTurn(user("PARENT_PRIVATE_DATA"), new CancellationSource().token()); }
        public void close() { handle.close(); service.close(); plugins.close(); root.close(); }
    }

    @Test void toolDelegationsRunConcurrentlyInIndependentContextsAndNotifyBeforeParentFinishes() throws Exception {
        try (var f = new Fixture()) {
            var requested = new CountDownLatch(2); var childRequests = new CopyOnWriteArrayList<GenerateOptions>();
            var subscriptions = new CopyOnWriteArrayList<Flow.Subscriber<? super StreamChunk>>();
            var counter = new AtomicInteger();
            f.child = (request, cancellation) -> {
                childRequests.add(request);
                return subscriber -> { subscriptions.add(subscriber); subscriber.onSubscribe(new Flow.Subscription() {
                    public void request(long n) { requested.countDown(); }
                    public void cancel() {}
                }); };
            };
            f.main = (request, cancellation) -> {
                if (counter.incrementAndGet() == 1) {
                    var chunks = new ArrayList<StreamChunk>();
                    for (int i = 0; i < 2; i++) {
                        String args = "{\"action\":\"spawn\",\"profile\":\"" + (i == 0 ? "correctness" : "complexity") + "\",\"task\":\"analyze supplied code\"}";
                        var call = new ToolCallBlock("call-" + i, "subagent", args);
                        chunks.add(new StreamChunk.BlockStart(i, "tool-call")); chunks.add(new StreamChunk.ToolCallDelta(i, call.id(), call.name(), args));
                        chunks.add(new StreamChunk.BlockEnd(i, call));
                    }
                    chunks.add(new StreamChunk.Finish(new FinishReason.ToolCalls())); return stream(chunks);
                }
                return stream(answer(text(request).contains("CHILD_RESULT") ? "COMBINED" : "waiting for background work"));
            };
            var executor = Executors.newSingleThreadExecutor();
            try {
                var run = executor.submit(f::run);
                assertTrue(requested.await(5, TimeUnit.SECONDS));
                assertEquals(2, childRequests.stream().map(GenerateOptions::sessionId).distinct().count());
                assertTrue(childRequests.stream().noneMatch(r -> text(r).contains("PARENT_PRIVATE_DATA")));
                assertTrue(childRequests.stream().flatMap(r -> r.tools().stream()).noneMatch(t -> t.name().equals("write_skill")));
                for (var subscriber : subscriptions) { answer("CHILD_RESULT").forEach(subscriber::onNext); subscriber.onComplete(); }
                assertInstanceOf(TurnEndReason.Completed.class, run.get(5, TimeUnit.SECONDS));
                assertTrue(f.log.deriveMessages().stream().flatMap(m -> m.content().stream()).anyMatch(b -> b instanceof TextBlock t && t.text().equals("COMBINED")));
                assertEquals(2, f.log.events().stream().filter(e -> e.data() instanceof SessionEventData.SubagentLinked).count());
                assertEquals(2, f.log.events().stream().filter(e -> e.data() instanceof SessionEventData.SubagentNotified).count());
            } finally { executor.shutdownNow(); }
        }
    }
    @Test void cancellationPropagatesAndParentWaitsForChildSettlement() throws Exception {
        try (var f = new Fixture()) {
            var reached = new CountDownLatch(1); var cancelled = new CountDownLatch(1); var spawned = new AtomicBoolean();
            f.main = (request, token) -> { if (spawned.compareAndSet(false, true)) f.service.spawn(f.id, "correctness", "check"); return stream(answer("waiting")); };
            f.child = (request, token) -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) { reached.countDown(); }
                public void cancel() { cancelled.countDown(); }
            });
            var executor = Executors.newSingleThreadExecutor(); var source = new CancellationSource();
            try {
                var run = executor.submit(() -> f.handle.agent().runTurn(user("start"), source.token()));
                assertTrue(reached.await(5, TimeUnit.SECONDS)); source.cancel();
                assertInstanceOf(TurnEndReason.Aborted.class, run.get(5, TimeUnit.SECONDS));
                assertTrue(cancelled.await(1, TimeUnit.SECONDS));
                assertTrue(f.log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.SubagentState s && s.status().equals("cancelled")));
            } finally { source.cancel(); executor.shutdownNow(); }
        }
    }
    @Test void depthAndOwnershipLimitsAreEnforcedByRuntime() throws Exception {
        try (var f = new Fixture()) {
            var rejected = new AtomicBoolean(); var spawned = new AtomicBoolean();
            f.main = (request, token) -> {
                if (spawned.compareAndSet(false, true)) {
                    var task = f.service.spawn(f.id, "correctness", "check");
                    assertThrows(IllegalArgumentException.class, () -> f.service.await(f.id, UUID.randomUUID().toString()));
                    assertNotNull(task.taskId());
                }
                return stream(answer("main"));
            };
            f.child = (request, token) -> {
                assertThrows(IllegalArgumentException.class, () -> f.service.spawn(request.sessionId(), "correctness", "nested"));
                rejected.set(true); return stream(answer("child"));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run()); assertTrue(rejected.get());
        }
    }
    @Test void deadlineCancelsChildAndReportsTimeoutRatherThanSuccess() throws Exception {
        try (var f = new Fixture(1, 1000)) {
            var spawned = new AtomicBoolean();
            f.main = (request, token) -> { if (spawned.compareAndSet(false, true)) f.service.spawn(f.id, "test-cases", "check"); return stream(answer("main")); };
            f.child = (request, token) -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) {} public void cancel() {}
            });
            assertInstanceOf(TurnEndReason.Completed.class, f.run());
            assertTrue(f.log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.SubagentState s && s.status().equals("timed_out")));
        }
    }
    @Test void restoresTaskInventoryAndExplicitlyResumesSavedChildWithoutReplayingOldTurn() throws Exception {
        try (var f = new Fixture()) {
            var id = new AtomicReference<String>(); var phase = new AtomicInteger(); var childCalls = new AtomicInteger();
            f.child = (request, token) -> { childCalls.incrementAndGet(); return stream(answer("saved-answer")); };
            f.main = (request, token) -> {
                if (phase.compareAndSet(0, 1)) id.set(f.service.spawn(f.id, "correctness", "first-task").taskId());
                return stream(answer("main"));
            };
            f.run(); assertEquals(1, childCalls.get()); f.handle.close();
            SessionLog restored = SessionLog.restore(f.id, f.log.events()); f.handle = f.create(restored);
            var once = new AtomicBoolean();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    assertEquals("completed", f.service.list(f.id).get(0).status());
                    assertEquals(1, childCalls.get());
                    f.service.send(f.id, id.get(), "follow-up");
                }
                return stream(answer("main"));
            };
            f.run(); assertEquals(2, childCalls.get());
            assertEquals(2, f.store.data.values().stream().flatMap(Collection::stream).filter(e -> e.data() instanceof SessionEventData.TurnStart).count());
        }
    }

    @Test void rejectsExcessConcurrentWorkAndStillSettlesTheAcceptedTask() throws Exception {
        try (var f = new Fixture(1, 5000)) {
            var once = new AtomicBoolean();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    var task = f.service.spawn(f.id, "correctness", "first");
                    assertThrows(IllegalArgumentException.class, () -> f.service.spawn(f.id, "complexity", "second"));
                    f.service.cancel(f.id, task.taskId());
                }
                return stream(answer("main"));
            };
            f.child = (request, token) -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) {} public void cancel() {}
            });
            assertInstanceOf(TurnEndReason.Completed.class, f.run());
            assertEquals(1, f.log.events().stream().filter(e -> e.data() instanceof SessionEventData.SubagentLinked).count());
        }
    }
    @Test void persistenceFailurePreventsChildExecutionAndDoesNotLeaveUnsettledActivation() throws Exception {
        try (var f = new Fixture()) {
            f.store.failAppend = true;
            var children = new AtomicInteger();
            f.child = (request, token) -> { children.incrementAndGet(); return stream(answer("unexpected")); };
            f.main = (request, token) -> {
                assertThrows(IllegalStateException.class, () -> f.service.spawn(f.id, "correctness", "check"));
                return stream(answer("main"));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run()); assertEquals(0, children.get());
        }
    }
    @Test void interruptedSavedActivationIsReportedWithoutAutomaticReplay() throws Exception {
        try (var f = new Fixture()) {
            String childId = UUID.randomUUID().toString(), taskId = UUID.randomUUID().toString();
            SessionLog.open(childId, f.store).append(new SessionEventData.UserMessage(user("old child input")));
            f.log.append(new SessionEventData.SubagentLinked(taskId, f.id, childId, "correctness", 1, List.of()));
            f.log.append(new SessionEventData.SubagentState(taskId, "running", "", null));
            var calls = new AtomicInteger();
            f.child = (request, token) -> { calls.incrementAndGet(); return stream(answer("unexpected")); };
            f.main = (request, token) -> {
                assertEquals("interrupted", f.service.list(f.id).get(0).status()); return stream(answer("main"));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run()); assertEquals(0, calls.get());
        }
    }

    @Test void corruptChildHistoryDoesNotPublishAnUnsettledPartialRestore() throws Exception {
        try (var f = new Fixture()) {
            String childId = UUID.randomUUID().toString(), taskId = UUID.randomUUID().toString();
            SessionLog.open(childId, f.store).append(new SessionEventData.UserMessage(user("old child input")));
            f.log.append(new SessionEventData.SubagentLinked(taskId, f.id, childId, "correctness", 1, List.of()));
            f.store.failLoad = true;
            assertThrows(IllegalStateException.class, f::run);
            assertFalse(f.service.isBound(f.id));
        }
    }

    @Test void forkToolSeedsOnlyCompletedTurnsAndReturnsOnlyFreshChildOutput() throws Exception {
        try (var f = new Fixture()) {
            f.handle.agent().runTurn(user("EARLIER_CODE"), new CancellationSource().token());
            List<SessionEvent> seed = f.log.events();
            var once = new AtomicBoolean(); var requests = new CopyOnWriteArrayList<GenerateOptions>();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    assertTrue(request.tools().stream().anyMatch(t -> t.name().equals("fork_agent")));
                    String args = "{\"profile\":\"correctness\",\"task\":\"CHECK_THE_EARLIER_CODE\"}";
                    var call = new ToolCallBlock("fork-call", "fork_agent", args);
                    return stream(List.of(new StreamChunk.BlockStart(0, "tool-call"),
                            new StreamChunk.ToolCallDelta(0, call.id(), call.name(), args),
                            new StreamChunk.BlockEnd(0, call), new StreamChunk.Finish(new FinishReason.ToolCalls())));
                }
                return stream(answer("parent-summary"));
            };
            f.child = (request, token) -> {
                requests.add(request);
                assertTrue(f.service.list(request.sessionId()).isEmpty());
                assertThrows(IllegalArgumentException.class, () -> f.service.fork(request.sessionId(), "correctness", "nested"));
                assertTrue(request.tools().stream().noneMatch(t -> t.name().equals("write_skill")));
                return stream(answer("FORK_FRESH_RESULT"));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run());
            assertEquals(1, requests.size());
            assertTrue(text(requests.get(0)).contains("EARLIER_CODE"));
            assertTrue(text(requests.get(0)).contains("CHECK_THE_EARLIER_CODE"));
            assertFalse(text(requests.get(0)).contains("PARENT_PRIVATE_DATA"));
            assertFalse(text(requests.get(0)).contains("fork-call"));
            var child = f.store.load(requests.get(0).sessionId());
            assertEquals(seed, child.subList(0, seed.size()));
            var metadata = f.log.events().stream().map(SessionEvent::data)
                    .filter(d -> d instanceof SessionEventData.SubagentForked).map(d -> (SessionEventData.SubagentForked) d).findFirst().orElseThrow();
            assertEquals(seed.size(), metadata.seedLength());
            assertEquals("FORK_FRESH_RESULT", f.log.events().stream().map(SessionEvent::data)
                    .filter(d -> d instanceof SessionEventData.SubagentState s && s.status().equals("completed"))
                    .map(d -> ((SessionEventData.SubagentState) d).result()).findFirst().orElseThrow());
        }
    }

    @Test void forkBeforeAnyCompletedTurnStartsWithoutParentHistory() throws Exception {
        try (var f = new Fixture()) {
            var once = new AtomicBoolean(); var requests = new CopyOnWriteArrayList<GenerateOptions>();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    var view = f.service.fork(f.id, "complexity", "EXPLICIT_FIRST_TASK");
                    assertEquals(SubagentMode.FORK, view.mode()); assertEquals(0, view.seedLength());
                }
                return stream(answer("main"));
            };
            f.child = (request, token) -> { requests.add(request); return stream(answer("child")); };
            f.run(); assertEquals(1, requests.size());
            assertFalse(text(requests.get(0)).contains("PARENT_PRIVATE_DATA"));
            assertTrue(text(requests.get(0)).contains("EXPLICIT_FIRST_TASK"));
        }
    }

    @Test void forkSnapshotSurvivesRebindingAndDoesNotOwnInheritedSubagents() throws Exception {
        try (var f = new Fixture()) {
            var oldTask = new AtomicReference<String>(); var forkTask = new AtomicReference<String>();
            var once = new AtomicBoolean();
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) oldTask.set(f.service.spawn(f.id, "complexity", "old-spawn").taskId());
                return stream(answer("OLD_PARENT_ANSWER"));
            };
            f.handle.agent().runTurn(user("ORIGINAL_PARENT_CODE"), new CancellationSource().token());
            var seed = f.log.events(); once.set(false);
            var childRequests = new CopyOnWriteArrayList<GenerateOptions>();
            f.child = (request, token) -> {
                childRequests.add(request);
                assertTrue(f.service.list(request.sessionId()).isEmpty());
                assertThrows(IllegalArgumentException.class, () -> f.service.await(request.sessionId(), oldTask.get()));
                return stream(answer("CHILD_ONLY_ANSWER"));
            };
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) forkTask.set(f.service.fork(f.id, "correctness", "fork-initial-task").taskId());
                return stream(answer("LATER_PARENT_ANSWER"));
            };
            f.handle.agent().runTurn(user("NEW_PARENT_SECRET"), new CancellationSource().token());
            assertEquals(1, childRequests.size());
            f.handle.close();
            var restored = SessionLog.restore(f.id, f.log.events());
            f.handle = f.create(restored); once.set(false);
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    var view = f.service.list(f.id).stream().filter(v -> v.taskId().equals(forkTask.get())).findFirst().orElseThrow();
                    assertEquals(SubagentMode.FORK, view.mode()); assertEquals(seed.size(), view.seedLength());
                    f.service.send(f.id, forkTask.get(), "CONTINUE_FORK");
                }
                return stream(answer("main"));
            };
            f.handle.agent().runTurn(user("EVEN_NEWER_PARENT_SECRET"), new CancellationSource().token());
            assertEquals(2, childRequests.size());
            assertTrue(text(childRequests.get(1)).contains("ORIGINAL_PARENT_CODE"));
            assertTrue(text(childRequests.get(1)).contains("CHILD_ONLY_ANSWER"));
            assertTrue(text(childRequests.get(1)).contains("CONTINUE_FORK"));
            assertFalse(text(childRequests.get(1)).contains("NEW_PARENT_SECRET"));
            assertFalse(text(childRequests.get(1)).contains("LATER_PARENT_ANSWER"));
            assertEquals(seed, f.store.load(childRequests.get(1).sessionId()).subList(0, seed.size()));
        }
    }

    @Test void failedForkNeverReturnsInheritedOrPreviousChildAnswer() throws Exception {
        try (var f = new Fixture()) {
            f.handle.agent().runTurn(user("old"), new CancellationSource().token());
            var once = new AtomicBoolean(); var taskId = new AtomicReference<String>();
            f.child = (request, token) -> { throw new IllegalStateException("model unavailable"); };
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) taskId.set(f.service.fork(f.id, "correctness", "check").taskId());
                return stream(answer("main"));
            };
            f.run();
            assertTrue(f.log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.SubagentState s
                    && s.taskId().equals(taskId.get()) && s.status().equals("failed") && s.result().isEmpty()));
            // A later successful child activation must not be reused as a failed activation's result either.
            f.child = (request, token) -> stream(answer("OLD_CHILD_ANSWER")); once.set(false);
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) f.service.send(f.id, taskId.get(), "retry once");
                return stream(answer("main"));
            };
            f.run(); once.set(false);
            f.child = (request, token) -> { throw new IllegalStateException("model unavailable again"); };
            f.run();
            var states = f.log.events().stream().map(SessionEvent::data)
                    .filter(d -> d instanceof SessionEventData.SubagentState s && s.taskId().equals(taskId.get()))
                    .map(d -> (SessionEventData.SubagentState) d).toList();
            assertEquals("failed", states.get(states.size() - 1).status());
            assertEquals("", states.get(states.size() - 1).result());
        }
    }

    @Test void forkSeedWriteFailureNeverExecutesChild() throws Exception {
        try (var f = new Fixture()) {
            f.run(); f.store.failAppend = true;
            var children = new AtomicInteger(); var once = new AtomicBoolean();
            f.child = (request, token) -> { children.incrementAndGet(); return stream(answer("unexpected")); };
            f.main = (request, token) -> {
                if (once.compareAndSet(false, true)) {
                    assertThrows(IllegalStateException.class, () -> f.service.fork(f.id, "correctness", "check"));
                    assertTrue(f.service.list(f.id).isEmpty());
                }
                return stream(answer("main"));
            };
            assertInstanceOf(TurnEndReason.Completed.class, f.run()); assertEquals(0, children.get());
        }
    }

    static final class MemoryStore implements ISessionRepository {
        final Map<String, List<SessionEvent>> data = new ConcurrentHashMap<>();
        volatile boolean failAppend, failLoad;
        public synchronized List<SessionEvent> load(String id) {
            if (failLoad) throw new IllegalStateException("simulated corrupt history");
            return List.copyOf(data.getOrDefault(id, List.of()));
        }
        public synchronized void append(String id, long revision, List<SessionEvent> events) {
            if (failAppend) throw new IllegalStateException("simulated persistence failure");
            var log = data.computeIfAbsent(id, ignored -> new ArrayList<>());
            if (log.size() != revision) throw new IllegalStateException("revision conflict"); log.addAll(events);
        }
        public boolean exists(String id) { return data.containsKey(id); }
        public String identity() { return "test-memory"; }
        public HistoryPage history(int offset, int limit) { return new HistoryPage(List.of(), false, 0); }
        public void delete(String id) { data.remove(id); }
        public List<Revision> listHistory(CancellationToken token) { return List.of(); }
        public Snapshot readHistory(Revision revision, CancellationToken token) { return new Snapshot(revision, load(revision.sessionId())); }
        public void close() {}
    }
}
