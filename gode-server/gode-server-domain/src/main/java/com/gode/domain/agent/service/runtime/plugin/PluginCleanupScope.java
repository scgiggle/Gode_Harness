package com.gode.domain.agent.service.runtime.plugin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * 管理一个插件拥有的清理操作。
 * 每次登记在关闭时执行一次；重复关闭不重复执行，也不等待其他线程的清理结束。
 */
public final class PluginCleanupScope implements AutoCloseable {

    /** 后登记的先清理。 */
    private final Deque<Runnable> cleanups = new ArrayDeque<>();

    private boolean closed;

    /**
     * 登记清理操作。
     * 作用域已经关闭时，在当前线程立即执行该操作，然后拒绝接管；清理失败则传播清理异常。
     */
    public void onDispose(Runnable cleanup) {
        Objects.requireNonNull(cleanup, "cleanup");

        synchronized (this) {
            if (!closed) {
                cleanups.addFirst(cleanup);
                return;
            }
        }

        // 不持有锁执行外部代码。
        cleanup.run();
        throw new IllegalStateException("Plugin cleanup scope is closed");
    }

    /** 逆序尝试所有清理操作，完成后报告首次异常，并附加后续异常。 */
    @Override
    public void close() {
        List<Runnable> pending;

        synchronized (this) {
            if (closed) {
                return;
            }

            closed = true;
            pending = new ArrayList<>(cleanups);
            cleanups.clear();
        }

        Throwable failure = null;

        // 后登记的先清理，一个失败也继续清理其他资源。
        for (Runnable cleanup : pending) {
            try {
                cleanup.run();
            } catch (RuntimeException | Error exception) {
                if (failure == null) {
                    failure = exception;
                } else if (failure != exception) {
                    failure.addSuppressed(exception);
                }
            }
        }

        if (failure instanceof RuntimeException exception) {
            throw exception;
        }

        if (failure instanceof Error error) {
            throw error;
        }
    }
}
