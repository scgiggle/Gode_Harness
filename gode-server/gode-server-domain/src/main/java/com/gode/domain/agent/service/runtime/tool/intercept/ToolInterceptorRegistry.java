package com.gode.domain.agent.service.runtime.tool.intercept;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 按注册顺序保存拦截器；每次调用取一个快照，撤销不破坏已经进入的调用。 */
public final class ToolInterceptorRegistry {
    private final Map<Object, ToolExecutionInterceptor> entries = new LinkedHashMap<>();

    private final ToolInterceptorRegistry parent;
    private final java.util.function.BooleanSupplier open;
    public ToolInterceptorRegistry() { this(null, () -> true); }
    public ToolInterceptorRegistry(ToolInterceptorRegistry parent, java.util.function.BooleanSupplier open) {
        this.parent = parent; this.open = Objects.requireNonNull(open);
    }

    public synchronized Runnable register(ToolExecutionInterceptor interceptor) {
        if (!open.getAsBoolean()) throw new IllegalStateException("Agent scope is closed");
        Objects.requireNonNull(interceptor, "interceptor");
        Object id = new Object();
        entries.put(id, interceptor);
        return () -> {
            synchronized (ToolInterceptorRegistry.this) { entries.remove(id); }
        };
    }

    public synchronized List<ToolExecutionInterceptor> all() { if (!open.getAsBoolean()) return List.of();
        var merged = new java.util.ArrayList<ToolExecutionInterceptor>();
        if (parent != null) merged.addAll(parent.all());
        merged.addAll(entries.values());
        return List.copyOf(merged); }
}
