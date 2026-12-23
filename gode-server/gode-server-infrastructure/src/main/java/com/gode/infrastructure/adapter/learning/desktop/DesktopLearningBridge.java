package com.gode.infrastructure.adapter.learning.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.learning.adapter.port.ILearningAccountPort;
import com.gode.domain.learning.notes.adapter.port.ILeetcodeNotesPort;
import com.gode.domain.learning.notes.adapter.port.NotesOperationException;
import com.gode.domain.learning.mistake.service.MistakeBookService;
import com.gode.domain.learning.recommend.adapter.port.IPracticeProgressPort;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Java 工具经本轮流请求 Electron；结果只接受匹配的请求、会话及一次性任务编号。 */
public final class DesktopLearningBridge implements ILeetcodeNotesPort, ILearningAccountPort, IPracticeProgressPort {
    private record Binding(String requestId, String owner, Consumer<Map<String,Object>> send) {}
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "desktop-learning-deadline"); thread.setDaemon(true); return thread;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    private final long requestTimeoutMs, cancelGraceMs;
    public DesktopLearningBridge() { this(75000, 10000); }
    public DesktopLearningBridge(long requestTimeoutMs, long cancelGraceMs) {
        if (requestTimeoutMs <= 0 || cancelGraceMs <= 0) throw new IllegalArgumentException("期限必须为正数");
        this.requestTimeoutMs = requestTimeoutMs; this.cancelGraceMs = cancelGraceMs;
    }
    private static final class Pending {
        final String sessionId, requestId, id, operation;
        final Binding binding;
        final boolean write;
        final CompletableFuture<JsonNode> result = new CompletableFuture<>();
        boolean dispatched, cancelling;
        Pending(String sessionId, String id, Binding binding, boolean write, String operation) {
            this.sessionId = sessionId; this.id = id; this.binding = binding;
            this.requestId = binding.requestId(); this.write = write; this.operation = operation;
        }
        synchronized void dispatch(JsonNode args) {
            if (result.isDone()) return;
            dispatched = true;
            try { binding.send().accept(Map.of("type", "desktop-tool", "taskId", id,
                    "sessionId", sessionId, "operation", operation, "arguments", args)); }
            catch (RuntimeException failure) { lost("桌面工具传输中断"); }
        }
        synchronized void lost(String message) {
            result.completeExceptionally(new NotesOperationException(write && dispatched ? "TOOL_OUTCOME_UNKNOWN" : "TOOL_ABORTED",
                    message + (write && dispatched ? "；保存结果未确认，请先核对原文，勿重复写入" : "；未确认操作结果")));
        }
    }
    private final Map<String, Binding> bindings = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    public void bind(String sessionId, String requestId, String owner, Consumer<Map<String,Object>> send) {
        MistakeBookService.owner(owner);
        if (bindings.putIfAbsent(sessionId, new Binding(requestId, owner, send)) != null) throw new IllegalStateException("学习工具已绑定其他请求");
    }
    public void unbind(String sessionId, String requestId) {
        bindings.computeIfPresent(sessionId, (key, binding) -> binding.requestId().equals(requestId) ? null : binding);
        pending.forEach((id, task) -> {
            if (task.sessionId.equals(sessionId) && task.requestId.equals(requestId)) {
                task.lost("本轮连接已结束");
            }
        });
    }
    @Override public String owner(String sessionId) {
        Binding binding = bindings.get(sessionId);
        if (binding == null) throw new IllegalArgumentException("请从桌面应用发起学习操作");
        return binding.owner();
    }
    @Override public CompletionStage<JsonNode> request(String sessionId, JsonNode args, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        Binding binding = bindings.get(sessionId);
        if (binding == null || binding.owner().equals("local")) throw new IllegalArgumentException("请先在桌面登录力扣账号");
        return dispatch(sessionId, args, cancellation, binding, "leetcode_notes", args.path("action").asText().equals("save"));
    }
    @Override public CompletionStage<Snapshot> read(String sessionId, List<String> slugs, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        if (slugs.size() > 24 || slugs.stream().anyMatch(s -> s == null || !s.matches("[a-zA-Z0-9-]{1,180}")))
            throw new IllegalArgumentException("推荐题目列表错误");
        Binding binding = bindings.get(sessionId);
        // 未绑定桌面的子 Agent 不能借用父级或其他会话的账号。
        if (binding == null || binding.owner().equals("local")) return CompletableFuture.completedFuture(Snapshot.unknown());
        var args = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        var rows = args.putArray("problemSlugs"); slugs.forEach(rows::add);
        return dispatch(sessionId, args, cancellation, binding, "practice_progress", false).thenApply(value -> {
            cancellation.throwIfCancelled();
            if (!value.path("signedIn").isBoolean() || !value.path("complete").isBoolean() || !value.path("statuses").isObject())
                throw new IllegalArgumentException("题目进度返回格式错误");
            Map<String, String> statuses = new HashMap<>();
            for (String slug : slugs) {
                JsonNode status = value.path("statuses").path(slug);
                if (!status.isMissingNode()) {
                    if (!status.isTextual() || !Set.of("ac", "notac").contains(status.textValue()))
                        throw new IllegalArgumentException("题目进度状态错误");
                    statuses.put(slug, status.textValue());
                }
            }
            return new Snapshot(value.path("signedIn").booleanValue(), value.path("complete").booleanValue(),
                    value.path("updatedAt").isTextual() ? value.path("updatedAt").textValue() : null, statuses);
        });
    }
    private CompletionStage<JsonNode> dispatch(String sessionId, JsonNode args, CancellationToken cancellation,
            Binding binding, String operation, boolean write) {
        String id = UUID.randomUUID().toString();
        Pending task = new Pending(sessionId, id, binding, write, operation);
        pending.put(id, task);
        var registration = cancellation.onCancel(() -> cancel(task));
        var watchdog = TIMER.schedule(() -> cancel(task), requestTimeoutMs, TimeUnit.MILLISECONDS);
        task.result.whenComplete((value, error) -> { pending.remove(id, task); registration.close(); watchdog.cancel(false); });
        task.dispatch(args);
        // 防止 unbind 恰好发生在读取 binding 与加入 pending 之间。
        if (bindings.get(sessionId) != binding) task.lost("本轮连接已结束");
        return task.result;
    }
    private void cancel(Pending task) {
        synchronized (task) {
            if (task.result.isDone() || task.cancelling) return;
            task.cancelling = true;
            if (!task.dispatched) { task.lost("桌面操作在派发前取消"); return; }
            try { task.binding.send().accept(Map.of("type", "desktop-tool-cancel", "taskId", task.id, "sessionId", task.sessionId)); }
            catch (RuntimeException failure) { task.lost("取消请求无法送达"); return; }
            // 跨进程失联无法证明远端停止；有限等待后只能报告未知，不能报告保存失败。
            var grace = TIMER.schedule(() -> task.lost("桌面未在取消宽限期内确认结算"), cancelGraceMs, TimeUnit.MILLISECONDS);
            task.result.whenComplete((value, error) -> grace.cancel(false));
        }
    }
    public void complete(String sessionId, String requestId, String id, boolean ok, JsonNode value, String error) {
        complete(sessionId, requestId, id, ok, value, error, null);
    }
    public void complete(String sessionId, String requestId, String id, boolean ok, JsonNode value, String error, String errorCode) {
        Pending task = pending.get(id); Binding binding = bindings.get(sessionId);
        if (task == null || binding == null || !task.sessionId.equals(sessionId) || !task.requestId.equals(requestId)
                || !binding.requestId().equals(requestId)) throw new IllegalArgumentException("桌面工具结果已过期或不匹配");
        if (ok) task.result.complete(Objects.requireNonNull(value));
        else task.result.completeExceptionally(new NotesOperationException(errorCode, error == null ? "笔记操作失败" : error));
    }
}
