package com.gode.domain.agent.service.runtime.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 保存工具执行监听器，并支持独立撤销每次注册。
 * 撤销注册不影响已经取得的快照，也不等待正在执行的回调结束。
 */
public final class ToolExecutionListenerRegistry {

    private final Map<Object, ToolExecutionListener> listeners =
            new LinkedHashMap<>();

    /** 注册监听器，返回用于撤销本次注册的动作；重复撤销无效。 */
    private final ToolExecutionListenerRegistry parent;
    private final java.util.function.BooleanSupplier open;
    public ToolExecutionListenerRegistry() { this(null, () -> true); }
    public ToolExecutionListenerRegistry(ToolExecutionListenerRegistry parent, java.util.function.BooleanSupplier open) {
        this.parent = parent; this.open = Objects.requireNonNull(open);
    }

    public synchronized Runnable register(
            ToolExecutionListener listener
    ) {
        if (!open.getAsBoolean()) throw new IllegalStateException("Agent scope is closed");
        Objects.requireNonNull(listener, "listener");

        // 每次注册使用独立标识，互不影响。
        Object registrationId = new Object();

        listeners.put(registrationId, listener);

        return () -> {
            synchronized (ToolExecutionListenerRegistry.this) {
                listeners.remove(registrationId);
            }
        };
    }

    /** 按注册顺序返回不可修改的列表快照。 */
    public synchronized List<ToolExecutionListener> all() {
        if (!open.getAsBoolean()) return List.of();
        var merged = new java.util.ArrayList<ToolExecutionListener>();
        if (parent != null) merged.addAll(parent.all());
        merged.addAll(listeners.values());
        return List.copyOf(merged);
    }
}
