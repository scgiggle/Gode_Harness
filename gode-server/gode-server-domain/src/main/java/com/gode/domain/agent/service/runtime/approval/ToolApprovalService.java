package com.gode.domain.agent.service.runtime.approval;

import com.gode.domain.agent.adapter.port.IToolApprovalPort;
import com.gode.domain.agent.model.valobj.approval.*;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation;
import com.gode.domain.agent.service.runtime.session.*;
import java.util.*;
import java.util.concurrent.*;

/** 一次性审批：日志先于展示及放行；取消、重复答复、跨会话和旧请求都不能授予权限。 */
public final class ToolApprovalService implements IToolApprovalPort {
    public record View(ApprovalRequest request, ApprovalOutcome outcome) {}
    private final SessionRuntimeRegistry sessions;
    private final com.gode.domain.agent.adapter.port.IRuntimeTelemetry telemetry;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    public ToolApprovalService(SessionRuntimeRegistry sessions) {
        this(sessions, com.gode.domain.agent.adapter.port.IRuntimeTelemetry.NOOP);
    }
    public ToolApprovalService(SessionRuntimeRegistry sessions, com.gode.domain.agent.adapter.port.IRuntimeTelemetry telemetry) {
        this.sessions = Objects.requireNonNull(sessions);
        this.telemetry = com.gode.domain.agent.service.runtime.telemetry.SafeRuntimeTelemetry.wrap(telemetry);
    }

    private static final class Pending {
        final SessionRuntimeRegistry.Binding binding;
        final ToolInvocation invocation;
        final ApprovalRequest request;
        final CompletableFuture<ApprovalOutcome> result = new CompletableFuture<>();
        boolean settling;
        Pending(SessionRuntimeRegistry.Binding binding, ToolInvocation invocation, String reason) {
            this.binding = binding; this.invocation = invocation;
            request = new ApprovalRequest(UUID.randomUUID().toString(), invocation.call().id(), invocation.name(),
                    invocation.call().arguments(), reason);
        }
    }

    @Override public CompletionStage<ApprovalOutcome> request(ToolInvocation invocation, String reason) {
        var operation = telemetry.start(com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Kind.USER_WAIT,
                invocation.context().observation(), Map.of("gode.wait.kind", "approval", "tool.name", invocation.name()));
        try {
            return requestInternal(invocation, reason).whenComplete((outcome, failure) -> {
                String status = failure != null ? "error" : switch (outcome) {
                    case ALLOWED_ONCE -> "success";
                    case REJECTED -> "blocked";
                    case CANCELLED -> "cancelled";
                    case UNAVAILABLE -> "error";
                };
                operation.finish(status, failure == null ? null : "APPROVAL_FAILED");
            });
        } catch (RuntimeException | Error failure) {
            operation.finish("error", "APPROVAL_FAILED");
            throw failure;
        }
    }

    private CompletionStage<ApprovalOutcome> requestInternal(ToolInvocation invocation, String reason) {
        if (invocation.cancellation().isCancelled()) return CompletableFuture.completedFuture(ApprovalOutcome.CANCELLED);
        SessionRuntimeRegistry.Binding binding;
        try { binding = sessions.require(invocation.context().sessionId()); }
        catch (IllegalStateException unavailable) { return CompletableFuture.completedFuture(ApprovalOutcome.UNAVAILABLE); }
        Pending task = new Pending(binding, invocation, reason);
        synchronized (task) {
            // 未成功记录请求时，既不发布按钮，也不执行工具。
            var event = binding.session().append(new SessionEventData.ApprovalRequested(task.request));
            pending.put(task.request.id(), task);
            try { binding.events().accept(event); }
            catch (RuntimeException unavailable) { resolve(task, ApprovalOutcome.UNAVAILABLE); }
        }
        var registration = invocation.cancellation().onCancel(() -> resolve(task, ApprovalOutcome.CANCELLED));
        task.result.whenComplete((outcome, failure) -> {
            pending.remove(task.request.id(), task);
            registration.close();
        });
        return task.result;
    }

    public void answer(String sessionId, String requestId, String approvalId, boolean allow) {
        Pending task = pending.get(approvalId);
        if (task == null || !task.binding.session().sessionId().equals(sessionId)
                || !task.binding.requestId().equals(requestId) || sessions.require(sessionId) != task.binding)
            throw new IllegalArgumentException("审批已结束或不属于当前请求");
        if (!resolve(task, allow ? ApprovalOutcome.ALLOWED_ONCE : ApprovalOutcome.REJECTED))
            throw new IllegalArgumentException("审批已结束，请勿重复确认");
    }

    private boolean resolve(Pending task, ApprovalOutcome choice) {
        synchronized (task) {
            if (task.result.isDone() || task.settling) return false;
            task.settling = true;
            if (task.invocation.cancellation().isCancelled()) choice = ApprovalOutcome.CANCELLED;
            try {
                var event = task.binding.session().append(new SessionEventData.ApprovalResolved(task.request.id(), choice));
                task.binding.events().accept(event);
                task.result.complete(choice);
            } catch (RuntimeException persistenceOrTransportFailure) {
                // 不能向流水线返回未审计的批准，或把失败包装成允许。
                task.result.completeExceptionally(persistenceOrTransportFailure);
            }
            return true;
        }
    }

    public void cancelRequest(String sessionId, String requestId) {
        pending.values().forEach(task -> {
            if (task.binding.session().sessionId().equals(sessionId) && task.binding.requestId().equals(requestId))
                resolve(task, ApprovalOutcome.CANCELLED);
        });
    }

    public static List<View> history(SessionLog session) {
        Map<String, View> views = new LinkedHashMap<>();
        for (var event : session.events()) {
            if (event.data() instanceof SessionEventData.ApprovalRequested requested)
                views.put(requested.request().id(), new View(requested.request(), null));
            else if (event.data() instanceof SessionEventData.ApprovalResolved resolved) {
                View old = views.get(resolved.approvalId());
                if (old != null) views.put(resolved.approvalId(), new View(old.request(), resolved.outcome()));
            }
        }
        return List.copyOf(views.values());
    }
}
