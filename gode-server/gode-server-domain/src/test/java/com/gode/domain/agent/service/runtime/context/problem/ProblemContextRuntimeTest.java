package com.gode.domain.agent.service.runtime.context.problem;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.context.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.service.runtime.ReactLoopAgent;
import com.gode.domain.agent.service.runtime.agent.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.*;
import com.gode.domain.agent.service.runtime.session.*;
import com.gode.domain.agent.service.runtime.tool.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ProblemContextRuntimeTest {
    final ObjectMapper json = new ObjectMapper();
    final AgentOptions options = new AgentOptions("fake", "fake", null, null, 128, List.of(), 6);
    final CancellationSource cancellation = new CancellationSource();
    final List<GenerateOptions> requests = new ArrayList<>();
    final ILlmRuntimePort model = (request, token) -> {
        requests.add(request); return stream("answer");
    };
    static Flow.Publisher<StreamChunk> stream(String text) {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            boolean sent;
            public void request(long n) { if (!sent) { sent = true;
                subscriber.onNext(new StreamChunk.BlockStart(0, "text"));
                subscriber.onNext(new StreamChunk.TextDelta(0, text));
                subscriber.onNext(new StreamChunk.BlockEnd(0, new TextBlock(text)));
                subscriber.onNext(new StreamChunk.Finish(new FinishReason.Stop())); subscriber.onComplete();
            }}
            public void cancel() { sent = true; }
        });
    }
    Message.User user(String text) { return new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(text)), new MessageSource.User()); }
    ProblemContextInput context(String slug, String code) {
        return new ProblemContextInput(new ProblemContextInput.Problem(slug, "statement-" + slug), code != null,
                code == null ? null : new ProblemContextInput.Code("java", code));
    }
    ReactLoopAgent loop(SessionLog session) {
        return new ReactLoopAgent("agent", "local", options, session, model,
                new DefaultToolRuntime(new InMemoryToolRegistry(), json));
    }
    TurnEndReason run(ReactLoopAgent loop, ProblemContextInput context) {
        return loop.runTurn(new AgentInput(user("question"), context), cancellation.token(), AgentListener.NONE, AgentRunObservation.ROOT);
    }
    long copies(GenerateOptions request, String text) {
        return request.messages().stream().flatMap(m -> m.content().stream()).filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast).filter(b -> b.text().contains(text)).count();
    }
    void commit(SessionLog log, AgentInput... inputs) {
        synchronized (log) { log.appendBatch(ProblemContextJournal.inputs(log, List.of(inputs))); }
    }

    @Test void unchangedContextAppearsOnceAcrossThreeTurns() {
        var log = new SessionLog("session"); var loop = loop(log); var context = context("two-sum", "code-v1");
        for (int i = 0; i < 3; i++) assertInstanceOf(TurnEndReason.Completed.class, run(loop, context));
        assertEquals(3, requests.size());
        for (var request : requests) { assertEquals(1, copies(request, "statement-two-sum")); assertEquals(1, copies(request, "code-v1")); }
        assertEquals(2, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSaved).count());
        assertEquals(3, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
    }

    @Test void codeChangeKeepsHistoricalVersionWithoutRepeatingStatement() {
        var log = new SessionLog("session"); var loop = loop(log);
        run(loop, context("two-sum", "code-v1")); run(loop, context("two-sum", "code-v2"));
        var last = requests.get(1);
        assertEquals(1, copies(last, "statement-two-sum")); assertEquals(1, copies(last, "code-v1")); assertEquals(1, copies(last, "code-v2"));
        var restored = SessionLog.restore("session", log.events());
        run(loop(restored), context("two-sum", "code-v2"));
        assertEquals(1, copies(requests.get(2), "code-v2"));
    }

    @Test void switchingBackReassertsCurrentProblemEvenIfOldSnapshotExists() {
        var log = new SessionLog("session"); var loop = loop(log);
        run(loop, context("two-sum", "same-code")); run(loop, context("valid-parentheses", "same-code")); run(loop, context("two-sum", "same-code"));
        assertEquals(2, copies(requests.get(2), "statement-two-sum"));
        assertEquals(3, copies(requests.get(2), "same-code")); // 同代码重新绑定题目，不误用旧题。
        assertEquals(3, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSaved).count());
    }

    @Test void optingOutDoesNotRestoreEditorCodeAndEmptySelectionClearsProblem() {
        var log = new SessionLog("session"); var loop = loop(log);
        run(loop, context("two-sum", "old-code")); run(loop, context("two-sum", null)); run(loop, context("two-sum", null));
        assertEquals(1, copies(requests.get(2), "old-code"));
        assertEquals(1, copies(requests.get(2), "本条消息未附带当前编辑器代码"));
        run(loop, new ProblemContextInput(null, false, null));
        assertEquals(1, copies(requests.get(3), "当前未选择题目"));
    }

    @Test void languageAndWhitespaceChangesAreNewCodeVersions() {
        var log = new SessionLog("session"); var loop = loop(log);
        run(loop, context("two-sum", "x"));
        run(loop, new ProblemContextInput(new ProblemContextInput.Problem("two-sum", "statement-two-sum"), true,
                new ProblemContextInput.Code("python", "x")));
        run(loop, context("two-sum", "x "));
        assertEquals(4, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSaved).count());
    }

    @Test void sessionsAreIsolated() {
        run(loop(new SessionLog("a")), context("two-sum", "code"));
        run(loop(new SessionLog("b")), context("two-sum", "code"));
        assertEquals(1, copies(requests.get(1), "statement-two-sum"));
    }

    @Test void compactionRestoresFullSnapshotFromLogWithoutDuplicatingVisibleParts() {
        var log = new SessionLog("session");
        commit(log, new AgentInput(user("first"), context("two-sum", "code-v1")));
        commit(log, new AgentInput(user("follow up"), context("two-sum", "code-v1")));
        var visible = SessionSurface.derive(log.events());
        log.append(new SessionEventData.UserMessage(new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock("summary")),
                new MessageSource.Context("context-compaction"))), new SurfaceOp.Replace(visible.get(0), visible.get(2)));
        assertEquals("restored", ProblemContextJournal.ensureVisible(log, cancellation.token()).action());
        int size = log.events().size(); ProblemContextJournal.ensureVisible(log, cancellation.token()); assertEquals(size, log.events().size());
        run(loop(log), context("two-sum", "code-v1"));
        assertEquals(1, copies(requests.get(0), "statement-two-sum")); assertEquals(1, copies(requests.get(0), "code-v1"));
    }

    @Test void queuedContextsOnlyTakeEffectWhenClaimedAndSurviveReplay() {
        var log = new SessionLog("session"); commit(log, new AgentInput(user("initial"), context("a", "v1")));
        var inbox = new SessionInbox(log);
        inbox.append(new AgentInput(user("B"), context("b", "v2")));
        inbox.append(new AgentInput(user("A again"), context("a", "v3")));
        assertEquals(1, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
        var restored = SessionLog.restore("session", log.events()); var restoredInbox = new SessionInbox(restored);
        assertEquals(2, restoredInbox.claim().size());
        assertEquals(3, restored.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
        assertTrue(new SessionInbox(restored).claim().isEmpty());
        var selected = restored.events().stream().map(SessionEvent::data).filter(SessionEventData.ProblemContextSelected.class::isInstance)
                .map(SessionEventData.ProblemContextSelected.class::cast).toList();
        assertEquals(ProblemContextInput.hash(context("a", "v3").codeText()), selected.get(2).codeHash());
    }

    @Test void droppedQueuedContextNeverBecomesSelected() {
        var log = new SessionLog("session"); var inbox = new SessionInbox(log);
        inbox.append(new AgentInput(user("discard"), context("b", "code"))); inbox.clear();
        assertFalse(new SessionInbox(log).hasPending());
        assertEquals(0, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
        assertTrue(log.deriveMessages().isEmpty());
    }

    @Test void failedAtomicCommitPublishesNeitherMessageNorSnapshot() {
        ISessionLogStore store = new ISessionLogStore() {
            public List<SessionEvent> load(String id) { return List.of(); }
            public void append(String id, long revision, List<SessionEvent> events) { throw new IllegalStateException("disk"); }
            public void close() {}
        };
        var log = SessionLog.open("session", store);
        assertThrows(IllegalStateException.class, () -> run(loop(log), context("a", "code")));
        assertTrue(log.events().isEmpty()); assertTrue(requests.isEmpty());
    }

    @Test void cancellationBeforeAdmissionDoesNotSaveContext() {
        var log = new SessionLog("session"); cancellation.cancel();
        assertThrows(CancellationException.class, () -> run(loop(log), context("a", "code")));
        assertTrue(log.events().isEmpty());
    }

    @Test void currentQuestionRemainsOutsideCompactionRange() {
        var log = new SessionLog("session");
        commit(log, new AgentInput(user("old"), context("a", "code1")));
        var current = user("current"); commit(log, new AgentInput(current, context("a", "code2")));
        var measure = new ContextTokenMeter(new HeuristicTokenEstimator(json)).measure(log, List.of());
        var range = new CompactionRangeSelector().select(log, measure, 0).orElseThrow();
        long currentSeq = log.events().stream().filter(e -> e.data() instanceof SessionEventData.UserMessage u
                && u.message().id().equals(current.id())).findFirst().orElseThrow().seq();
        assertTrue(range.endSeq() < currentSeq);
    }

    @Test void steeringFreezesActiveRequestAndMaterializesNextStep() throws Exception {
        var log = new SessionLog("session"); var requests = new CopyOnWriteArrayList<GenerateOptions>();
        var first = new AtomicReference<Flow.Subscriber<? super StreamChunk>>(); var ready = new CountDownLatch(1);
        ILlmRuntimePort delayed = (request, token) -> {
            requests.add(request);
            if (requests.size() > 1) return stream("updated");
            return subscriber -> { first.set(subscriber); subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) { ready.countDown(); }
                public void cancel() {}
            }); };
        };
        var loop = new ReactLoopAgent("agent", "local", options, log, delayed, new DefaultToolRuntime(new InMemoryToolRegistry(), json));
        var worker = Executors.newSingleThreadExecutor();
        try {
            var running = worker.submit(() -> run(loop, context("a", "code-a")));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            loop.steer(new AgentInput(user("switch to B"), context("b", "code-b")));
            assertEquals(0, copies(requests.get(0), "code-b"));
            assertEquals(1, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
            first.get().onNext(new StreamChunk.Finish(new FinishReason.Stop())); first.get().onComplete();
            assertInstanceOf(TurnEndReason.Completed.class, running.get(5, TimeUnit.SECONDS));
            assertEquals(2, requests.size()); assertEquals(1, copies(requests.get(1), "code-b"));
        } finally { cancellation.cancel(); worker.shutdownNow(); }
    }

    @Test void scopedAgentWrapperPreservesStructuredInputs() {
        var log = new SessionLog("session"); var agents = new AgentRegistry();
        Runnable unregister = agents.registerFactory(c -> loop(c.session()));
        var tools = new InMemoryToolRegistry();
        var scope = new com.gode.domain.agent.service.runtime.scope.AgentCapabilityScope(tools, new ModelContextRegistry(),
                new ToolExecutionListenerRegistry(), new com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry());
        try (var handle = agents.create(new AgentCreation("agent", "local", log, options, model,
                new DefaultToolRuntime(tools, json), null, scope.prompts(), scope))) {
            for (int i = 0; i < 2; i++) assertInstanceOf(TurnEndReason.Completed.class,
                    handle.agent().runTurn(new AgentInput(user("question"), context("a", "code")), cancellation.token(), AgentListener.NONE));
            assertEquals(1, copies(requests.get(1), "statement-a"));
            assertEquals(2, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
        } finally { unregister.run(); }
    }

    @Test void oversizedRequiredContextFailsBeforeCallingModel() {
        var log = new SessionLog("session");
        IContextCompaction noOp = new IContextCompaction() {
            public CompletionStage<CompactionResult> compactIfNeeded(SessionLog s, List<ToolSchema> tools, CompactionBudget b, CancellationToken c) {
                return CompletableFuture.completedFuture(new CompactionResult.Skipped(
                        new ContextTokenMeter(new HeuristicTokenEstimator(json)).measure(s, tools), CompactionResult.SkipReason.NO_COMPACTABLE_RANGE));
            }
            public CompletionStage<OverflowRecoveryResult> recoverOverflow(SessionLog s, List<ToolSchema> t, CancellationToken c) { throw new AssertionError(); }
        };
        var loop = new ReactLoopAgent("agent", "local", options, log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json),
                noOp, new CompactionBudget(1024, 128, 0, .8, 0));
        assertInstanceOf(TurnEndReason.Error.class, run(loop, context("a", "x".repeat(8000)))); assertTrue(requests.isEmpty());
    }

    @Test void loopRestoresSnapshotHiddenByAutomaticCompactionBeforeSendingRequest() {
        var log = new SessionLog("session"); run(loop(log), context("a", "code-v1"));
        IContextCompaction compact = new IContextCompaction() {
            public CompletionStage<CompactionResult> compactIfNeeded(SessionLog s, List<ToolSchema> tools, CompactionBudget b, CancellationToken c) {
                var before = new ContextTokenMeter(new HeuristicTokenEstimator(json)).measure(s, tools);
                var visible = SessionSurface.derive(s.events());
                var range = new CompactionRange(visible.get(0), visible.get(2));
                var replacement = s.append(new SessionEventData.UserMessage(new Message.User(UUID.randomUUID().toString(),
                        List.of(new TextBlock("summary")), new MessageSource.Context("context-compaction"))),
                        new SurfaceOp.Replace(range.startSeq(), range.endSeq()));
                return CompletableFuture.completedFuture(new CompactionResult.Compacted(before, range, replacement));
            }
            public CompletionStage<OverflowRecoveryResult> recoverOverflow(SessionLog s, List<ToolSchema> t, CancellationToken c) { throw new AssertionError(); }
        };
        var loop = new ReactLoopAgent("agent", "local", options, log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json),
                compact, new CompactionBudget(10000, 128, 0, .8, 0));
        assertInstanceOf(TurnEndReason.Completed.class, run(loop, context("a", "code-v1")));
        assertEquals(1, copies(requests.get(1), "statement-a")); assertEquals(1, copies(requests.get(1), "code-v1"));
    }

    @Test void forkCompactionProtectsChildTaskInsteadOfPinningCompletedParentQuestion() {
        var parent = new SessionLog("parent"); commit(parent, new AgentInput(user("parent question"), context("a", "code")));
        String id = UUID.randomUUID().toString(); var child = new SessionLog(id); child.seed(parent.events());
        child.append(new SessionEventData.SubagentForked(UUID.randomUUID().toString(), UUID.randomUUID().toString(), id, parent.events().size()));
        child.append(new SessionEventData.TurnStart(1));
        var task = child.append(new SessionEventData.UserMessage(new Message.User("child-task", List.of(new TextBlock("check complexity")),
                new MessageSource.Context("subagent-task"))));
        child.append(new SessionEventData.UserMessage(new Message.User("catalog", List.of(new TextBlock("catalog")), new MessageSource.Context("skill-catalog"))));
        var measurement = new ContextTokenMeter(new HeuristicTokenEstimator(json)).measure(child, List.of());
        var range = new CompactionRangeSelector().select(child, measurement, 0).orElseThrow();
        assertTrue(range.endSeq() < task.seq());
        assertEquals(SessionSurface.derive(parent.events()).get(0).longValue(), range.startSeq());
    }
}
