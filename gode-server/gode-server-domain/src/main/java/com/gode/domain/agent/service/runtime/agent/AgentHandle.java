package com.gode.domain.agent.service.runtime.agent;

import com.gode.domain.agent.model.valobj.runtime.AgentInput;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.session.TurnEndReason;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * 一个 Agent 的所有权句柄。释放时先拒绝新任务，再取消并等待当前执行，最后关闭执行器。
 * Agent 只暴露操作入口；调用方和工厂所属插件都能释放这个句柄。
 */
public final class AgentHandle implements AutoCloseable {
    private final SessionLog session;
    private final AgentDriver driver;
    private final Runnable claim;
    private final Runnable release;
    private final Consumer<AgentHandle> unregister;
    private final CompletableFuture<Void> disposed = new CompletableFuture<>();
    private final Agent agent = new ManagedAgent();
    private Run active;
    private boolean closing;
    private Thread disposingThread;

    private record Run(CancellationSource cancellation, Thread thread, CompletableFuture<Void> settled) {}

    AgentHandle(SessionLog session, AgentDriver driver, Runnable claim, Runnable release, Consumer<AgentHandle> unregister) {
        this.session = Objects.requireNonNull(session);
        this.driver = Objects.requireNonNull(driver);
        this.claim = claim;
        this.release = release;
        this.unregister = unregister;
    }

    public SessionLog session() { return session; }
    public Agent agent() { return agent; }

    synchronized boolean executingOnCurrentThread() {
        return (active != null && active.thread() == Thread.currentThread()) || disposingThread == Thread.currentThread();
    }

    /** 可从执行回调中发起异步释放；返回值完成前不能释放该 Agent 依赖的共享资源。 */
    public CompletionStage<Void> dispose() {
        Run running;
        synchronized (this) {
            if (closing) return disposed.minimalCompletionStage();
            closing = true;
            running = active;
        }
        if (running == null) finishDispose();
        else {
            try { running.cancellation().cancel(); }
            finally { running.settled().whenComplete((ignored, failure) -> finishDispose()); }
        }
        return disposed.minimalCompletionStage();
    }

    private void finishDispose() {
        synchronized (this) { disposingThread = Thread.currentThread(); }
        try {
            try { driver.close(); }
            finally { unregister.accept(this); }
            disposed.complete(null);
        } catch (RuntimeException | Error failure) {
            disposed.completeExceptionally(failure);
        } finally {
            synchronized (this) { disposingThread = null; }
        }
    }

    /** 同步等待释放；执行线程自身应使用 dispose()，避免等待自己。 */
    @Override public void close() {
        if (executingOnCurrentThread())
            throw new IllegalStateException("Use asynchronous dispose from an Agent execution callback");
        dispose().toCompletableFuture().join();
    }

    private final class ManagedAgent implements Agent {
        @Override public String sessionId() { return session.sessionId(); }

        @Override public TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener) {
            return runTurn(input, cancellation, listener, com.gode.domain.agent.model.valobj.runtime.AgentRunObservation.ROOT);
        }

        @Override public TurnEndReason runTurn(Message.User input, CancellationToken cancellation, AgentListener listener,
                com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
            return runInput(new AgentInput(input), cancellation, listener, observation);
        }

        @Override public TurnEndReason runTurn(AgentInput input, CancellationToken cancellation, AgentListener listener) {
            return runInput(input, cancellation, listener, com.gode.domain.agent.model.valobj.runtime.AgentRunObservation.ROOT);
        }

        private TurnEndReason runInput(AgentInput input, CancellationToken cancellation, AgentListener listener,
                com.gode.domain.agent.model.valobj.runtime.AgentRunObservation observation) {
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(cancellation, "cancellation");
            Objects.requireNonNull(listener, "listener");
            cancellation.throwIfCancelled();
            Run running;
            synchronized (AgentHandle.this) {
                if (closing) throw new IllegalStateException("Agent is disposed");
                if (active != null) throw new IllegalStateException("Agent already has a running turn");
                claim.run();
                running = new Run(new CancellationSource(), Thread.currentThread(), new CompletableFuture<>());
                active = running;
            }
            try (var registration = cancellation.onCancel(running.cancellation()::cancel)) {
                running.cancellation().token().throwIfCancelled();
                return driver.runTurn(input, running.cancellation().token(), listener, Objects.requireNonNull(observation));
            } finally {
                synchronized (AgentHandle.this) {
                    active = null;
                    release.run();
                }
                running.settled().complete(null);
            }
        }

        @Override public void cancel() {
            Run running;
            synchronized (AgentHandle.this) { running = active; }
            if (running != null) running.cancellation().cancel();
        }

        @Override public void steer(Message.User input) {
            steer(new AgentInput(input));
        }

        @Override public void steer(AgentInput input) {
            synchronized (AgentHandle.this) {
                if (closing || active == null || active.cancellation().token().isCancelled())
                    throw new IllegalStateException("本轮已结束或正在停止，请作为新消息发送");
                driver.steer(Objects.requireNonNull(input));
            }
        }
    }
}
