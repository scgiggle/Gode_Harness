package com.gode.domain.agent.service.runtime.plugin.load;

import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import java.util.*;

/** Dependency-first lazy loading with cycle diagnostics and batch rollback; shares the existing lifecycle manager. */
public final class ConfiguredPluginLoader {
    private final PluginManager manager;
    private final HarnessServices services;
    private final PluginCatalog catalog;
    private final PluginLoadPlan plan;
    public ConfiguredPluginLoader(PluginManager manager, HarnessServices services, PluginCatalog catalog, PluginLoadPlan plan) {
        this.manager = manager; this.services = services; this.catalog = catalog; this.plan = plan;
    }
    public PluginAssembly load(List<String> roots, Set<String> requiredRoots, Set<String> loopDependencies) throws Exception {
        var assembly = new PluginAssembly(manager);
        try {
            for (String id : roots) {
                if (!plan.enabled(id)) {
                    if (requiredRoots.contains(id)) throw new IllegalArgumentException("Required plugin is disabled: " + id);
                    continue;
                }
                load(id, assembly, new LinkedHashSet<>(), loopDependencies);
            }
            return assembly;
        } catch (Exception | Error failure) {
            try { assembly.close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
    private void load(String id, PluginAssembly assembly, LinkedHashSet<String> visiting, Set<String> loopDependencies) throws Exception {
        if (manager.installed().contains(id)) return;
        if (!plan.enabled(id)) throw new IllegalArgumentException("Required dependency is disabled: " + id);
        if (!visiting.add(id)) throw new IllegalArgumentException("Plugin dependency cycle: " + visiting + " -> " + id);
        var definition = catalog.require(id);
        HarnessPlugin plugin = Objects.requireNonNull(definition.factory().apply(plan.config(id)), "Plugin factory returned null");
        if (!id.equals(plugin.id())) throw new IllegalArgumentException("Plugin factory id mismatch: " + id);
        for (String dependency : new TreeSet<>(plugin.dependencies())) load(dependency, assembly, visiting, loopDependencies);
        for (ServiceKey<?> key : plugin.requiredServices()) {
            String owner;
            try { owner = services.owner(key); }
            catch (IllegalStateException missing) { owner = catalog.provider(key); }
            load(owner, assembly, visiting, loopDependencies);
        }
        Set<String> dependencies = new HashSet<>();
        if (plugin instanceof com.gode.domain.agent.service.runtime.agent.AgentLoopPlugin) {
            dependencies.addAll(manager.installed()); dependencies.addAll(loopDependencies);
        }
        assembly.start(plugin, dependencies);
        for (var key : definition.exports()) if (!services.owner(key).equals(id))
            throw new IllegalStateException("Plugin did not export its declared service: " + key.name());
        visiting.remove(id);
    }
}
