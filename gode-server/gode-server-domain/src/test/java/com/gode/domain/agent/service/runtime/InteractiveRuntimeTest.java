package com.gode.domain.agent.service.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.interaction.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.agent.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.interaction.*;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.builtin.*;
import com.gode.domain.agent.service.runtime.session.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class InteractiveRuntimeTest {
    final ObjectMapper json = new ObjectMapper();
    final AgentOptions options = new AgentOptions("fake", "fake", null, null, 128, List.of(), 6);
    final ToolExecutionContext context = new ToolExecutionContext("agent", "user", "session", 1, 1);
    final List<UserQuestionRequest.Item> questions = List.of(new UserQuestionRequest.Item("mode", "How to help?", "Mode",
            List.of(new UserQuestionRequest.Option("Hint", ""), new UserQuestionRequest.Option("Review", "")), false));
    Message.User user(String text) { return new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(text)), new MessageSource.User()); }
    List<StreamChunk> answer(String text) { return List.of(new StreamChunk.BlockStart(0, "text"), new StreamChunk.TextDelta(0, text),
            new StreamChunk.BlockEnd(0, new TextBlock(text)), new StreamChunk.Finish(new FinishReason.Stop())); }
    Flow.Publisher<StreamChunk> stream(List<StreamChunk> chunks) {
        return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            boolean sent;
            public void request(long n) { if (!sent) { sent = true; chunks.forEach(subscriber::onNext); subscriber.onComplete(); } }
            public void cancel() { sent = true; }
        });
    }
    static void await(CountDownLatch latch) throws Exception { assertTrue(latch.await(5, TimeUnit.SECONDS)); }

    @Test void steeringLeavesActiveRequestFrozenAndStartsAnotherStepEvenAfterPlainAnswer() throws Exception {
        var log = new SessionLog("session"); var requests = new CopyOnWriteArrayList<GenerateOptions>();
        var ready = new CountDownLatch(1); var first = new AtomicReference<Flow.Subscriber<? super StreamChunk>>();
        ILlmRuntimePort model = (request, token) -> {
            requests.add(request);
            if (requests.size() > 1) return stream(answer("updated"));
            return subscriber -> { first.set(subscriber); subscriber.onSubscribe(new Flow.Subscription() {
                public void request(long n) { ready.countDown(); } public void cancel() {}
            }); };
        };
        var registry = new InMemoryToolRegistry();
        var loop = new ReactLoopAgent("agent", "user", options, log, model, new DefaultToolRuntime(registry, json));
        var executor = Executors.newSingleThreadExecutor(); var cancel = new CancellationSource();
        try {
            var run = executor.submit(() -> loop.runTurn(user("initial"), cancel.token()));
            await(ready);
            var extra = user("only hints"); loop.steer(extra);
            assertEquals(1, requests.get(0).messages().size());
            assertEquals(1, log.deriveMessages().size()); // queued input is not yet model-visible
            answer("old answer").forEach(first.get()::onNext); first.get().onComplete();
            assertInstanceOf(TurnEndReason.Completed.class, run.get(5, TimeUnit.SECONDS));
            assertEquals(2, requests.size());
            assertEquals(extra, requests.get(1).messages().get(2));
            assertEquals(1, log.events().stream().filter(e -> e.data() instanceof SessionEventData.TurnStart).count());
            assertThrows(IllegalStateException.class, () -> loop.steer(user("too late")));
        } finally { cancel.cancel(); executor.shutdownNow(); }
    }

    @Test void steeringDuringToolWaitIsAdmittedAfterTheWholeToolGroup() throws Exception {
        var registry = new InMemoryToolRegistry(); var toolReady = new CountDownLatch(1);
        var toolResult = new CompletableFuture<ToolExecutionResult>(); var requests = new ArrayList<GenerateOptions>();
        registry.register(new RuntimeTool() {
            public ToolSchema schema() { return new ToolSchema("hold", "hold", json.createObjectNode().put("type", "object")); }
            public boolean isAvailable(ToolExecutionContext ctx) { return true; }
            public void validateArguments(com.fasterxml.jackson.databind.JsonNode args) {}
            public CompletionStage<ToolExecutionResult> execute(String id, com.fasterxml.jackson.databind.JsonNode args, ToolExecutionContext ctx, CancellationToken token) {
                toolReady.countDown(); return toolResult;
            }
        });
        var call = new ToolCallBlock("call", "hold", "{}");
        ILlmRuntimePort model = (request, token) -> {
            requests.add(request);
            return requests.size() == 1 ? stream(List.of(new StreamChunk.BlockStart(0, "tool-call"),
                    new StreamChunk.ToolCallDelta(0, call.id(), call.name(), call.arguments()), new StreamChunk.BlockEnd(0, call),
                    new StreamChunk.Finish(new FinishReason.ToolCalls()))) : stream(answer("done"));
        };
        var log = new SessionLog("session"); var loop = new ReactLoopAgent("agent", "user", options, log, model, new DefaultToolRuntime(registry, json));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var run = executor.submit(() -> loop.runTurn(user("initial"), new CancellationSource().token()));
            await(toolReady); var extra = user("check boundaries"); loop.steer(extra);
            toolResult.complete(ToolExecutionResult.success(List.of(new TextBlock("tool done"))));
            assertInstanceOf(TurnEndReason.Completed.class, run.get(5, TimeUnit.SECONDS));
            var history = requests.get(1).messages();
            assertInstanceOf(Message.ToolResult.class, history.get(2)); assertEquals(extra, history.get(3));
        } finally { toolResult.complete(ToolExecutionResult.success(List.of())); executor.shutdownNow(); }
    }

    @Test void cancellationDiscardsQueuedInputWithoutPretendingItWasExecuted() throws Exception {
        var ready = new CountDownLatch(1); var log = new SessionLog("session");
        ILlmRuntimePort model = (request, token) -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            public void request(long n) { ready.countDown(); } public void cancel() {}
        });
        var loop = new ReactLoopAgent("agent", "user", options, log, model, new DefaultToolRuntime(new InMemoryToolRegistry(), json));
        var cancellation = new CancellationSource(); var executor = Executors.newSingleThreadExecutor();
        try {
            var run = executor.submit(() -> loop.runTurn(user("initial"), cancellation.token()));
            await(ready); var extra = user("pending"); loop.steer(extra); cancellation.cancel();
            assertInstanceOf(TurnEndReason.Aborted.class, run.get(5, TimeUnit.SECONDS));
            assertFalse(log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.UserMessage m && m.message().id().equals(extra.id())));
            assertTrue(log.events().stream().anyMatch(e -> e.data() instanceof SessionEventData.InboxSettled m && !m.claimed()));
            assertFalse(new SessionInbox(SessionLog.restore("session", log.events())).hasPending());
        } finally { cancellation.cancel(); executor.shutdownNow(); }
    }

    @Test void questionWaitsForValidMatchingHumanAnswerAndPersistsBeforeResuming() {
        var sessions = new SessionRuntimeRegistry(); var log = new SessionLog("session"); var events = new ArrayList<SessionEvent>();
        sessions.bind(log, "request", events::add); var service = new UserQuestionService(sessions);
        var pending = service.ask("call", questions, context, new CancellationSource().token()).toCompletableFuture();
        assertFalse(pending.isDone()); var request = UserQuestionService.history(log).get(0).request();
        var answer = new UserQuestionAnswer(UserQuestionAnswer.Status.ANSWERED, List.of(new UserQuestionAnswer.Item("mode", List.of("Hint"), "")));
        assertThrows(IllegalArgumentException.class, () -> service.answer("other", "request", request.id(), answer));
        assertThrows(IllegalArgumentException.class, () -> service.answer("session", "old-request", request.id(), answer));
        assertThrows(IllegalArgumentException.class, () -> service.answer("session", "request", request.id(),
                new UserQuestionAnswer(UserQuestionAnswer.Status.ANSWERED, List.of(new UserQuestionAnswer.Item("mode", List.of("Unknown"), "")))));
        assertFalse(pending.isDone());
        service.answer("session", "request", request.id(), answer);
        assertEquals(answer, pending.join()); assertEquals(2, events.size());
        assertEquals(answer, UserQuestionService.history(SessionLog.restore("session", log.events())).get(0).answer());
        assertThrows(IllegalArgumentException.class, () -> service.answer("session", "request", request.id(), answer));
    }

    @Test void skipAndCancellationNeverBecomeDefaultAnswers() {
        var sessions = new SessionRuntimeRegistry(); var log = new SessionLog("session"); sessions.bind(log, "request", ignored -> {});
        var service = new UserQuestionService(sessions); var cancellation = new CancellationSource();
        var first = service.ask("first", questions, context, cancellation.token()).toCompletableFuture();
        var id = UserQuestionService.history(log).get(0).request().id();
        service.answer("session", "request", id, new UserQuestionAnswer(UserQuestionAnswer.Status.SKIPPED, List.of()));
        assertEquals(UserQuestionAnswer.Status.SKIPPED, first.join().status());
        var second = service.ask("second", questions, context, cancellation.token()).toCompletableFuture(); cancellation.cancel();
        assertEquals(UserQuestionAnswer.Status.CANCELLED, second.join().status());
        assertTrue(second.join().answers().isEmpty());
    }

    @Test void unavailableOrFailedPersistenceNeverPublishesAQuestion() {
        var sessions = new SessionRuntimeRegistry(); var service = new UserQuestionService(sessions);
        assertThrows(IllegalStateException.class, () -> service.ask("call", questions, context, new CancellationSource().token()));
        var notifications = new AtomicInteger();
        var log = SessionLog.open("session", new ISessionLogStore() {
            public List<SessionEvent> load(String id) { return List.of(); }
            public void append(String id, long revision, List<SessionEvent> batch) { throw new IllegalStateException("disk full"); }
            public void close() {}
        });
        sessions.bind(log, "request", ignored -> notifications.incrementAndGet());
        assertThrows(IllegalStateException.class, () -> service.ask("call", questions, context, new CancellationSource().token()));
        assertEquals(0, notifications.get());
    }

    @Test void restartCancelsQuestionsAndQueuedInputWithoutReplayingThem() {
        var log = new SessionLog("session"); var request = new UserQuestionRequest(UUID.randomUUID().toString(), "call", questions);
        log.append(new SessionEventData.TurnStart(1));
        log.append(new SessionEventData.QuestionRequested(request));
        new SessionInbox(log).append(user("queued"));
        InterruptedSessionRecovery.recover(log);
        assertEquals(UserQuestionAnswer.Status.CANCELLED, UserQuestionService.history(log).get(0).answer().status());
        assertFalse(new SessionInbox(log).hasPending());
        assertTrue(log.deriveMessages().isEmpty());
        int count = log.size(); InterruptedSessionRecovery.recover(log); assertEquals(count, log.size());
    }
}
