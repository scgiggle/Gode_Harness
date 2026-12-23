package com.gode.domain.agent.service.runtime.agent;

import com.gode.domain.agent.model.valobj.runtime.AgentInput;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 与 Loop 无关的工厂入口和生命周期所有权记录。工厂唯一，替换前需停止旧插件。
 * 同一日志可暂时绑定候选执行器用于模型配置事务，但同一会话不可并发执行。
 */
public final class AgentRegistry {
    private Provider provider;
    private final Set<String> runningSessions = ConcurrentHashMap.newKeySet();

    private static final class Provider {
        final AgentFactory factory;
        final Set<AgentHandle> handles = new LinkedHashSet<>();
        final java.util.concurrent.CompletableFuture<Void> disposed = new java.util.concurrent.CompletableFuture<>();
        boolean closing;
        Provider(AgentFactory factory) { this.factory = factory; }
    }

    /** 返回只撤销本次注册的清理动作；撤销等待该工厂创建的全部 Agent 收尾。 */
    public synchronized Runnable registerFactory(AgentFactory factory) {
        Objects.requireNonNull(factory, "factory");
        if (provider != null) throw new IllegalStateException("An Agent factory is already registered");
        Provider installed = new Provider(factory);
        provider = installed;
        return () -> unregister(installed);
    }

    /** 创建完成后才发布句柄；创建期间工厂被撤销时清理候选执行器并拒绝发布。 */
    public synchronized AgentHandle create(AgentCreation creation) {
        Objects.requireNonNull(creation, "creation");
        Provider owner = provider;
        if (owner == null || owner.closing) throw new IllegalStateException("No active Agent factory; load a Loop plugin");
        AgentDriver raw;
        try { raw = Objects.requireNonNull(owner.factory.create(creation), "factory driver"); }
        catch (RuntimeException | Error failure) {
            if (creation.scope() != null) try { creation.scope().close(); }
            catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        AgentDriver driver = creation.scope() == null ? raw : new AgentDriver() {
            public com.gode.domain.agent.model.valobj.session.TurnEndReason runTurn(
                    com.gode.domain.agent.model.valobj.llm.Message.User input,
                    com.gode.domain.agent.adapter.port.CancellationToken cancellation, AgentListener listener) {
                return runTurn(input, cancellation, listener, com.gode.domain.agent.model.valobj.runtime.AgentRunObservation.ROOT);
            }
            public com.gode.domain.agent.model.valobj.session.TurnEndReason runTurn(
                    com.gode.domain.agent.model.valobj.llm.Message.User input,
                    com.gode.domain.agent.adapter.port.CancellationToken cancellation, AgentListener listener,
                    com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
                try { creation.scope().beginTurn(cancellation); return raw.runTurn(input, cancellation, listener, observation); }
                finally { creation.scope().endTurn(); }
            }
            public void steer(com.gode.domain.agent.model.valobj.llm.Message.User input) { raw.steer(input); }
            public com.gode.domain.agent.model.valobj.session.TurnEndReason runTurn(AgentInput input,
                    com.gode.domain.agent.adapter.port.CancellationToken cancellation, AgentListener listener,
                    com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
                try { creation.scope().beginTurn(cancellation); return raw.runTurn(input, cancellation, listener, observation); }
                finally { creation.scope().endTurn(); }
            }
            public void steer(AgentInput input) { raw.steer(input); }
            public void close() { try { raw.close(); } finally { creation.scope().close(); } }
        };
        if (provider != owner || owner.closing) {
            var failure = new IllegalStateException("Agent factory was stopped during creation");
            try { driver.close(); }
            catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        String id = creation.session().sessionId();
        AgentHandle handle = new AgentHandle(creation.session(), driver,
                () -> {
                    if (!runningSessions.add(id)) throw new IllegalStateException("Session already has a running Agent");
                }, () -> runningSessions.remove(id), released -> {
                    synchronized (AgentRegistry.this) { owner.handles.remove(released); }
                });
        owner.handles.add(handle);
        return handle;
    }

    private void unregister(Provider installed) {
        ArrayList<AgentHandle> owned;
        synchronized (this) {
            if (provider != installed) return;
            checkPluginStopThread();
            owned = installed.closing ? null : new ArrayList<>(installed.handles);
            installed.closing = true;
        }
        if (owned == null) { installed.disposed.join(); return; }
        // 先取消全部，再等待；不持有注册表锁等待执行器关闭。
        Throwable failure = null;
        try {
            owned.forEach(handle -> handle.agent().cancel());
            var settlements = owned.stream().map(handle -> handle.dispose().toCompletableFuture())
                    .toArray(java.util.concurrent.CompletableFuture[]::new);
            java.util.concurrent.CompletableFuture.allOf(settlements).join();
        } catch (RuntimeException | Error cleanup) {
            failure = cleanup;
        } finally {
            synchronized (this) { if (provider == installed) provider = null; }
        }
        if (failure == null) installed.disposed.complete(null);
        else installed.disposed.completeExceptionally(failure);
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
    }

    /** 同步停用不能发生在所属 Agent 的执行回调中，否则会等待自身收尾。 */
    public synchronized void checkPluginStopThread() {
        if (provider != null) for (var handle : provider.handles)
            if (handle.executingOnCurrentThread())
                throw new IllegalStateException("Stop plugins outside Agent execution callbacks; use handle.dispose for an Agent");
    }
}
