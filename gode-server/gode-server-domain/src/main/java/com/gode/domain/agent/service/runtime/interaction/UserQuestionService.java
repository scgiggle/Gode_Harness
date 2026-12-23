package com.gode.domain.agent.service.runtime.interaction;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.interaction.*;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.service.runtime.session.*;
import java.util.*;
import java.util.concurrent.*;

/** 阻塞式人类问答：持久化先于展示、答复先于唤醒，绑定当前会话和请求。 */
public final class UserQuestionService implements IUserQuestionPort {
    public record View(UserQuestionRequest request, UserQuestionAnswer answer) {}
    private final SessionRuntimeRegistry sessions;
    private final IRuntimeTelemetry telemetry;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private static final class Pending {
        final SessionRuntimeRegistry.Binding binding;
        final CancellationToken cancellation;
        final UserQuestionRequest request;
        final CompletableFuture<UserQuestionAnswer> result = new CompletableFuture<>();
        boolean settling;
        Pending(SessionRuntimeRegistry.Binding binding, CancellationToken cancellation, UserQuestionRequest request) {
            this.binding = binding; this.cancellation = cancellation; this.request = request;
        }
    }
    public UserQuestionService(SessionRuntimeRegistry sessions) { this(sessions, IRuntimeTelemetry.NOOP); }
    public UserQuestionService(SessionRuntimeRegistry sessions, IRuntimeTelemetry telemetry) {
        this.sessions = Objects.requireNonNull(sessions);
        this.telemetry = com.gode.domain.agent.service.runtime.telemetry.SafeRuntimeTelemetry.wrap(telemetry);
    }

    public CompletionStage<UserQuestionAnswer> ask(String callId, List<UserQuestionRequest.Item> questions,
            ToolExecutionContext context, CancellationToken cancellation) {
        var operation = telemetry.start(IRuntimeTelemetry.Kind.USER_WAIT, context.observation(),
                Map.of("gode.wait.kind", "question", "tool.name", "ask_user_question"));
        try {
            return askInternal(callId, questions, context, cancellation).whenComplete((answer, failure) -> {
                String status = failure != null ? "error" : switch (answer.status()) {
                    case ANSWERED -> "success";
                    case SKIPPED -> "skipped";
                    case CANCELLED -> "cancelled";
                    case UNAVAILABLE -> "error";
                };
                operation.finish(status, failure == null ? null : "QUESTION_FAILED");
            });
        } catch (RuntimeException | Error failure) {
            operation.finish(com.gode.domain.agent.service.runtime.telemetry.TelemetryLlmCall.isCancellation(failure) ? "cancelled" : "error", "QUESTION_FAILED");
            throw failure;
        }
    }

    private CompletionStage<UserQuestionAnswer> askInternal(String callId, List<UserQuestionRequest.Item> questions,
            ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        var binding = sessions.require(context.sessionId());
        var task = new Pending(binding, cancellation, new UserQuestionRequest(UUID.randomUUID().toString(), callId, questions));
        synchronized (task) {
            var event = binding.session().append(new SessionEventData.QuestionRequested(task.request));
            pending.put(task.request.id(), task);
            try { binding.events().accept(event); }
            catch (RuntimeException unavailable) {
                resolve(task, new UserQuestionAnswer(UserQuestionAnswer.Status.UNAVAILABLE, List.of()));
            }
        }
        var registration = cancellation.onCancel(() -> resolve(task, UserQuestionAnswer.cancelled()));
        task.result.whenComplete((answer, failure) -> {
            pending.remove(task.request.id(), task); registration.close();
        });
        return task.result.minimalCompletionStage();
    }

    public void answer(String sessionId, String requestId, String questionId, UserQuestionAnswer answer) {
        var task = pending.get(questionId);
        if (task == null || !task.binding.session().sessionId().equals(sessionId)
                || !task.binding.requestId().equals(requestId) || sessions.require(sessionId) != task.binding)
            throw new IllegalArgumentException("问题已结束或不属于当前请求");
        if (answer.status() != UserQuestionAnswer.Status.ANSWERED && answer.status() != UserQuestionAnswer.Status.SKIPPED)
            throw new IllegalArgumentException("只允许回答或跳过问题");
        if (answer.status() == UserQuestionAnswer.Status.ANSWERED) validate(task.request, answer);
        if (!resolve(task, answer)) throw new IllegalArgumentException("问题已结束，请勿重复提交");
    }

    private static void validate(UserQuestionRequest request, UserQuestionAnswer answer) {
        if (request.questions().size() != answer.answers().size()) throw new IllegalArgumentException("请回答所有问题");
        Set<String> seen = new HashSet<>();
        for (var item : answer.answers()) {
            var question = request.questions().stream().filter(q -> q.id().equals(item.id())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("答复的问题不存在"));
            var allowed = question.options().stream().map(UserQuestionRequest.Option::label).toList();
            if (!seen.add(item.id()) || !allowed.containsAll(item.selected())
                    || (!question.multiSelect() && item.selected().size() > 1)
                    || (item.selected().isEmpty() && item.custom().isBlank()))
                throw new IllegalArgumentException("请选择有效选项或填写回答");
        }
    }

    private boolean resolve(Pending task, UserQuestionAnswer answer) {
        synchronized (task) {
            if (task.result.isDone() || task.settling) return false;
            task.settling = true;
            if (task.cancellation.isCancelled()) answer = UserQuestionAnswer.cancelled();
            try {
                var event = task.binding.session().append(new SessionEventData.QuestionResolved(task.request.id(), answer));
                task.binding.events().accept(event);
                task.result.complete(answer);
            } catch (RuntimeException failure) { task.result.completeExceptionally(failure); }
            return true;
        }
    }

    public void cancelRequest(String sessionId, String requestId) {
        pending.values().forEach(task -> {
            if (task.binding.session().sessionId().equals(sessionId) && task.binding.requestId().equals(requestId))
                resolve(task, UserQuestionAnswer.cancelled());
        });
    }

    public static List<View> history(SessionLog session) {
        Map<String, View> views = new LinkedHashMap<>();
        for (var event : session.events()) {
            if (event.data() instanceof SessionEventData.QuestionRequested asked)
                views.put(asked.request().id(), new View(asked.request(), null));
            else if (event.data() instanceof SessionEventData.QuestionResolved resolved) {
                var old = views.get(resolved.questionId());
                if (old != null) views.put(resolved.questionId(), new View(old.request(), resolved.answer()));
            }
        }
        return List.copyOf(views.values());
    }
}
