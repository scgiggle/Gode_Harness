package com.gode.domain.agent.service.runtime.plugin;

import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.tool.InMemoryToolRegistry;
import com.gode.domain.agent.service.runtime.tool.ToolExecutionListenerRegistry;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import com.gode.domain.agent.service.runtime.plugin.service.HarnessServices;
import com.gode.domain.agent.service.runtime.plugin.service.ServiceKey;

/**
 * 通用插件生命周期。显式依赖必须先启动，逆序关闭；失败只撤销本次装配。
 * 外部装配与清理在管理器锁外运行，避免等待 Agent 收尾时阻塞其回调。
 */
public final class PluginManager implements AutoCloseable {
    public enum State { STARTING, STARTED, STOPPING }
    private final InMemoryToolRegistry tools;
    private final ToolExecutionListenerRegistry listeners;
    private final ToolInterceptorRegistry interceptors;
    private final ModelContextRegistry modelContexts;
    private final AgentRegistry agents;
    private final HarnessServices services;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final CompletableFuture<Void> shutdown = new CompletableFuture<>();
    private boolean closed;
    private Thread closingThread;

    private static final class Entry {
        final PluginContext context;
        final Set<String> dependencies;
        final Thread startingThread = Thread.currentThread();
        final CompletableFuture<Void> startup = new CompletableFuture<>();
        final CompletableFuture<Void> stopped = new CompletableFuture<>();
        boolean ready;
        boolean stopping;
        Thread stoppingThread;
        Entry(PluginContext context, Set<String> dependencies) {
            this.context = context;
            this.dependencies = dependencies;
        }
    }

    public PluginManager(InMemoryToolRegistry tools) {
        this(tools, new ToolExecutionListenerRegistry());
    }
    public PluginManager(InMemoryToolRegistry tools, ToolExecutionListenerRegistry listeners) {
        this(tools, listeners, new ToolInterceptorRegistry());
    }
    public PluginManager(InMemoryToolRegistry tools, ToolExecutionListenerRegistry listeners, ToolInterceptorRegistry interceptors) {
        this(tools, listeners, interceptors, new ModelContextRegistry());
    }
    public PluginManager(InMemoryToolRegistry tools, ToolExecutionListenerRegistry listeners,
            ToolInterceptorRegistry interceptors, ModelContextRegistry modelContexts) {
        this(tools, listeners, interceptors, modelContexts, new AgentRegistry());
    }
    public PluginManager(InMemoryToolRegistry tools, ToolExecutionListenerRegistry listeners,
            ToolInterceptorRegistry interceptors, ModelContextRegistry modelContexts, AgentRegistry agents) {
        this(tools, listeners, interceptors, modelContexts, agents, new HarnessServices());
    }
    public PluginManager(InMemoryToolRegistry tools, ToolExecutionListenerRegistry listeners,
            ToolInterceptorRegistry interceptors, ModelContextRegistry modelContexts, AgentRegistry agents, HarnessServices services) {
        this.tools = Objects.requireNonNull(tools);
        this.listeners = Objects.requireNonNull(listeners);
        this.interceptors = Objects.requireNonNull(interceptors);
        this.modelContexts = Objects.requireNonNull(modelContexts);
        this.agents = Objects.requireNonNull(agents);
        this.services = Objects.requireNonNull(services);
    }

    public void start(HarnessPlugin plugin) throws Exception {
        Objects.requireNonNull(plugin, "plugin");
        String id = requireId(plugin.id());
        Set<String> required = new HashSet<>(Objects.requireNonNull(plugin.dependencies(), "dependencies"));
        Set<ServiceKey<?>> imports = Set.copyOf(Objects.requireNonNull(plugin.requiredServices(), "requiredServices"));
        Entry entry;
        synchronized (this) {
            if (closed) throw new IllegalStateException("Plugin manager is closed");
            if (entries.containsKey(id)) throw new IllegalStateException("Plugin is already installed: " + id);
            for (ServiceKey<?> key : imports) required.add(services.owner(key));
            for (String dependency : required) {
                Entry provider = entries.get(requireId(dependency));
                if (dependency.equals(id) || provider == null || !provider.ready || provider.stopping)
                    throw new IllegalStateException("Plugin " + id + " requires a started plugin: " + dependency);
            }
            entry = new Entry(new PluginContext(tools, listeners, interceptors, modelContexts, agents, services, id, imports), Set.copyOf(required));
            entries.put(id, entry);
        }
        try {
            plugin.apply(entry.context);
            entry.context.activate();
            synchronized (this) {
                if (closed || entry.stopping || entries.get(id) != entry)
                    throw new IllegalStateException("Plugin was stopped during startup: " + id);
                entry.ready = true;
            }
        } catch (Exception | Error failure) {
            boolean clean;
            synchronized (this) {
                clean = !entry.stopping;
                entry.stopping = true;
                if (clean) entry.stoppingThread = Thread.currentThread();
            }
            entry.startup.complete(null);
            try {
                if (clean) finishStop(id, entry);
                else entry.stopped.join();
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        } finally {
            entry.startup.complete(null);
        }
    }

    /** 停止提供方前必须先停止依赖方；重复或并发停止会等待同一次清理完成。 */
    public void stop(String pluginId) {
        requireId(pluginId);
        agents.checkPluginStopThread();
        Entry entry;
        boolean owner;
        synchronized (this) {
            entry = entries.get(pluginId);
            if (entry == null) return;
            for (var item : entries.entrySet())
                if (!item.getKey().equals(pluginId) && item.getValue().dependencies.contains(pluginId))
                    throw new IllegalStateException("Stop dependent plugin first: " + item.getKey());
            owner = !entry.stopping;
            if (owner) {
                entry.stopping = true;
                entry.ready = false;
                entry.stoppingThread = Thread.currentThread();
            } else if (entry.stoppingThread == Thread.currentThread()
                    || (entry.startingThread == Thread.currentThread() && !entry.startup.isDone())) return;
        }
        if (owner) {
            if (entry.startingThread != Thread.currentThread()) entry.startup.join();
            finishStop(pluginId, entry);
        } else entry.stopped.join();
    }

    private void finishStop(String id, Entry entry) {
        Throwable failure = null;
        try {
            entry.context.close();
        } catch (RuntimeException | Error cleanup) {
            failure = cleanup;
        } finally {
            synchronized (this) { entries.remove(id, entry); }
        }
        if (failure == null) entry.stopped.complete(null);
        else entry.stopped.completeExceptionally(failure);
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
    }

    /** 返回成功启动且未进入停用阶段的插件，按装配顺序排列。 */
    public synchronized List<String> installed() {
        return entries.entrySet().stream().filter(item -> item.getValue().ready && !item.getValue().stopping)
                .map(Map.Entry::getKey).toList();
    }

    public synchronized Optional<State> state(String id) {
        Entry entry = entries.get(requireId(id));
        return entry == null ? Optional.empty() : Optional.of(entry.stopping ? State.STOPPING
                : entry.ready ? State.STARTED : State.STARTING);
    }

    @Override public void close() {
        agents.checkPluginStopThread();
        List<String> ids;
        synchronized (this) {
            if (closed) {
                if (closingThread == Thread.currentThread()) return;
                ids = null;
            } else {
                closed = true;
                closingThread = Thread.currentThread();
                ids = new ArrayList<>(entries.keySet());
                Collections.reverse(ids);
            }
        }
        if (ids == null) { shutdown.join(); return; }
        Throwable failure = null;
        for (String id : ids) try { stop(id); }
        catch (RuntimeException | Error cleanup) {
            if (failure == null) failure = cleanup;
            else if (failure != cleanup) failure.addSuppressed(cleanup);
        }
        if (failure == null) shutdown.complete(null);
        else shutdown.completeExceptionally(failure);
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
    }

    private static String requireId(String id) {
        if (Objects.requireNonNull(id, "pluginId").isBlank()) throw new IllegalArgumentException("Plugin id must not be blank");
        return id;
    }
}
