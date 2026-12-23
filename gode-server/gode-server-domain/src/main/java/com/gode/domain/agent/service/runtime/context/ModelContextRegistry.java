package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import java.util.*;

/** 按注册顺序执行上下文扩展，插件清理时撤销。异常阻止本次模型请求。 */
public final class ModelContextRegistry {
    private final Map<Object, ModelContextContributor> contributors = new LinkedHashMap<>();

    private final ModelContextRegistry parent;
    private final java.util.function.BooleanSupplier open;
    public ModelContextRegistry() { this(null, () -> true); }
    public ModelContextRegistry(ModelContextRegistry parent, java.util.function.BooleanSupplier open) {
        this.parent = parent; this.open = Objects.requireNonNull(open);
    }
    public Runnable register(ModelContextContributor contributor) { return register(new Object(), contributor); }
    /** A named child contribution shadows the same section in its ancestor. */
    public synchronized Runnable register(Object id, ModelContextContributor contributor) {
        if (!open.getAsBoolean()) throw new IllegalStateException("Agent scope is closed");
        Objects.requireNonNull(id);
        if (contributors.containsKey(id)) throw new IllegalArgumentException("Duplicate prompt section: " + id);
        contributors.put(id, Objects.requireNonNull(contributor));
        var active = new java.util.concurrent.atomic.AtomicBoolean(true);
        return () -> { synchronized (this) { if (active.compareAndSet(true, false)) contributors.remove(id); } };
    }

    private synchronized Map<Object, ModelContextContributor> visible() {
        if (!open.getAsBoolean()) return Map.of();
        var merged = new LinkedHashMap<Object, ModelContextContributor>();
        if (parent != null) merged.putAll(parent.visible());
        merged.putAll(contributors);
        return merged;
    }

    public boolean continueBeforeFinish(SessionLog session, ToolExecutionContext context, CancellationToken cancellation) {
        boolean continued = false;
        for (var contributor : visible().values()) {
            cancellation.throwIfCancelled();
            continued |= contributor.beforeTurnEnd(session, context, cancellation);
        }
        return continued;
    }

    public void contribute(SessionLog session, ToolExecutionContext context, CancellationToken cancellation) {
        List<ModelContextContributor> snapshot;
        synchronized (this) { snapshot = List.copyOf(visible().values()); }
        for (var contributor : snapshot) {
            cancellation.throwIfCancelled();
            contributor.contribute(session, context, cancellation);
        }
        cancellation.throwIfCancelled();
    }
}
