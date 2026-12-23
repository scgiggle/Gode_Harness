package com.gode.infrastructure.adapter.workbench.editor;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.workbench.editor.adapter.port.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Java→Electron→编辑器的本轮任务桥接。取消后等待桌面确认；可能已应用但失联时报告结果未知。 */
public final class DesktopEditorBridge implements IEditorPort, AutoCloseable {
    private record Binding(String requestId, Consumer<Map<String,Object>> send) {}
    private final Map<String, Binding> bindings = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, task -> {
        var thread = new Thread(task, "desktop-editor-deadline"); thread.setDaemon(true); return thread;
    });
    private volatile boolean closed;
    public DesktopEditorBridge() { timer.setRemoveOnCancelPolicy(true); }
    private static final class Pending {
        final String sessionId, taskId;
        final Binding binding;
        final boolean proposal;
        final CompletableFuture<JsonNode> result = new CompletableFuture<>();
        boolean dispatched, cancelling;
        Pending(String sessionId, Binding binding, boolean proposal) {
            this.sessionId = sessionId; this.binding = binding; this.proposal = proposal; taskId = UUID.randomUUID().toString();
        }
        synchronized void lost(String message) {
            result.completeExceptionally(new EditorOperationException(proposal && dispatched ? "TOOL_OUTCOME_UNKNOWN" : "EDITOR_UNAVAILABLE",
                    message + (proposal && dispatched ? "；应用结果未确认，请读取当前代码核对，不要自动重试。" : "；未修改代码。")));
        }
    }
    public void bind(String sessionId, String requestId, Consumer<Map<String,Object>> send) {
        if (closed || bindings.putIfAbsent(sessionId, new Binding(requestId, send)) != null) throw new IllegalStateException("编辑器请求不可绑定");
    }
    public void unbind(String sessionId, String requestId) {
        bindings.computeIfPresent(sessionId, (id, binding) -> binding.requestId().equals(requestId) ? null : binding);
        pending.values().forEach(task -> { if (task.sessionId.equals(sessionId) && task.binding.requestId().equals(requestId)) task.lost("本轮连接已结束"); });
    }
    public CompletionStage<JsonNode> request(String sessionId, String operation, JsonNode arguments, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        if (!Set.of("read_editor", "propose_editor_edit").contains(operation)) throw new IllegalArgumentException("未知编辑器操作");
        Binding binding = bindings.get(sessionId);
        if (closed || binding == null) throw new EditorOperationException("EDITOR_UNAVAILABLE", "请从桌面应用的对话发起编辑器操作。");
        Pending task = new Pending(sessionId, binding, operation.equals("propose_editor_edit"));
        pending.put(task.taskId, task);
        var registration = cancellation.onCancel(() -> cancel(task));
        var watchdog = timer.schedule(() -> cancel(task), task.proposal ? 600000 : 15000, TimeUnit.MILLISECONDS);
        task.result.whenComplete((value, failure) -> { pending.remove(task.taskId, task); registration.close(); watchdog.cancel(false); });
        synchronized (task) {
            if (!task.result.isDone()) {
                task.dispatched = true;
                try { binding.send().accept(Map.of("type", "editor-tool", "taskId", task.taskId, "sessionId", sessionId,
                        "operation", operation, "arguments", arguments)); }
                catch (RuntimeException failure) { task.lost("编辑器请求无法送达"); }
            }
        }
        if (bindings.get(sessionId) != binding) task.lost("本轮连接已结束");
        return task.result;
    }
    private void cancel(Pending task) {
        synchronized (task) {
            if (task.result.isDone() || task.cancelling) return;
            task.cancelling = true;
            if (!task.dispatched) { task.lost("编辑器操作在派发前取消"); return; }
            try { task.binding.send().accept(Map.of("type", "editor-tool-cancel", "taskId", task.taskId, "sessionId", task.sessionId)); }
            catch (RuntimeException failure) { task.lost("编辑器取消请求无法送达"); return; }
            var grace = timer.schedule(() -> task.lost("桌面未确认取消结算"), 2500, TimeUnit.MILLISECONDS);
            task.result.whenComplete((value, failure) -> grace.cancel(false));
        }
    }
    public void complete(String sessionId, String requestId, String taskId, boolean ok, JsonNode value, String error, String code) {
        Pending task = pending.get(taskId); Binding binding = bindings.get(sessionId);
        if (task == null || binding != task.binding || !task.sessionId.equals(sessionId) || !task.binding.requestId().equals(requestId))
            throw new IllegalArgumentException("编辑器结果已过期或不匹配");
        if (ok) task.result.complete(Objects.requireNonNull(value));
        else task.result.completeExceptionally(new EditorOperationException(code, error == null ? "编辑器操作失败" : error));
    }
    public void close() {
        closed = true; pending.values().forEach(task -> task.lost("编辑器服务关闭")); bindings.clear(); timer.shutdownNow();
    }
}
