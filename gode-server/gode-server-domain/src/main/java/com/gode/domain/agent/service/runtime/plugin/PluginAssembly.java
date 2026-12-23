package com.gode.domain.agent.service.runtime.plugin;

import com.gode.domain.agent.service.runtime.plugin.service.ServiceKey;
import java.util.*;

/** 应用装配的一组插件，仍使用同一管理器；关闭时只停止本组，保持服务提供方存活。 */
public final class PluginAssembly implements AutoCloseable {
    private final PluginManager manager;
    private final List<String> owned = new ArrayList<>();
    private boolean closed;
    public PluginAssembly(PluginManager manager) { this.manager = Objects.requireNonNull(manager); }
    public void start(HarnessPlugin plugin) throws Exception { start(plugin, Set.of()); }
    public void start(HarnessPlugin plugin, Set<String> additionalDependencies) throws Exception {
        if (closed) throw new IllegalStateException("Plugin assembly is closed");
        Set<String> required = new HashSet<>(plugin.dependencies()); required.addAll(additionalDependencies);
        manager.start(new HarnessPlugin() {
            public String id() { return plugin.id(); }
            public Set<String> dependencies() { return Set.copyOf(required); }
            public Set<ServiceKey<?>> requiredServices() { return plugin.requiredServices(); }
            public void apply(PluginContext context) throws Exception { plugin.apply(context); }
        });
        owned.add(plugin.id());
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        Throwable failure = null;
        for (int i = owned.size() - 1; i >= 0; i--) try { manager.stop(owned.get(i)); }
        catch (RuntimeException | Error cleanup) {
            if (failure == null) failure = cleanup;
            else if (failure != cleanup) failure.addSuppressed(cleanup);
        }
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
    }
}
