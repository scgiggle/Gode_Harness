package com.gode.domain.agent.service.runtime.tool.schedule;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.adapter.port.IToolRuntimePort;
import com.gode.domain.agent.adapter.port.ToolCallPlan;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.telemetry.SafeRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.telemetry.ToolTelemetry;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import java.util.*;
import java.util.concurrent.*;

/** 单个模型步骤的有界滚动调度器。独占调用形成屏障；策略和最终结果按模型顺序提交。 */
public final class ToolCallScheduler {
    private final IToolRuntimePort tools;
    private final int maxParallel;

    public ToolCallScheduler(IToolRuntimePort tools, int maxParallel) {
        this.tools = Objects.requireNonNull(tools, "tools");
        if (maxParallel < 1 || maxParallel > 16) throw new IllegalArgumentException("maxParallel must be 1..16");
        this.maxParallel = maxParallel;
    }

    public interface Events {
        void onCall(ToolCallBlock call);
        void onStarted(ToolCallBlock call);
        void onResult(ToolCallBlock call, ToolExecutionResult result);
        /** 工具整体观察由调用方管理；普通调用方不必接入监控。 */
        default IRuntimeTelemetry.Operation observation(ToolCallBlock call) { return IRuntimeTelemetry.NONE; }
    }

    public record Batch(List<ToolExecutionResult> results, Throwable failure) {
        public Batch { results = List.copyOf(results); }
        public void throwIfFailed() {
            if (failure instanceof Error fatal) throw fatal;
            if (failure != null) throw new IllegalStateException(
                    "Tool dispatch failed; an outcome may be unknown. Do not automatically retry", failure);
        }
    }

    public Batch execute(List<ToolCallBlock> calls, ToolExecutionContext context,
            CancellationToken cancellation, Events events) {
        return new Run(List.copyOf(calls), context, cancellation, events).execute();
    }

    private final class Run {
        private final List<Slot> slots = new ArrayList<>();
        private final CancellationToken cancellation;
        private final Events events;
        private final ToolExecutionContext context;
        private final BlockingQueue<Slot> settled = new LinkedBlockingQueue<>();
        private final Set<Slot> active = new HashSet<>();
        private final List<ToolExecutionResult> results = new ArrayList<>();
        private Throwable failure;
        private int next;
        private int committed;
        private boolean exclusive;
        private boolean interrupted;

        Run(List<ToolCallBlock> calls, ToolExecutionContext context, CancellationToken cancellation, Events events) {
            this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
            this.events = Objects.requireNonNull(events, "events");
            this.context = Objects.requireNonNull(context, "context");
            // 在任何策略运行之前捕获全批原工具身份。
            for (ToolCallBlock call : calls) {
                Slot slot = new Slot(call);
                try { slot.plan = Objects.requireNonNull(tools.plan(call, context, cancellation), "plan"); }
                catch (Throwable problem) { slot.planningFailure = problem; }
                slots.add(slot);
            }
        }

        Batch execute() {
            ExecutorService workers = Executors.newFixedThreadPool(maxParallel, runnable -> {
                Thread thread = new Thread(runnable, "gode-tool-body");
                thread.setDaemon(true);
                return thread;
            });
            try {
                // 等待起点是本批可调度时刻，不把 prepare 或 worker 等待误算成线程池排队。
                for (Slot slot : slots) slot.admissionWait = queue(slot, "scheduler", context.observation());
                while (committed < slots.size()) {
                    collectReady();
                    commitReady();
                    if (next < slots.size() && !stopped() && !exclusive && active.size() < maxParallel) {
                        Slot slot = slots.get(next);
                        boolean parallel = safe(slot);
                        if (parallel || active.isEmpty()) {
                            next++;
                            start(slot, parallel, workers);
                            continue;
                        }
                    }
                    if (!active.isEmpty()) {
                        collectOne();
                        continue;
                    }
                    if (next < slots.size() && stopped()) {
                        Slot slot = slots.get(next++);
                        finishWait(slot.admissionWait, failure == null ? "cancelled" : "skipped");
                        notifySafely(() -> events.onCall(slot.call));
                        slot.raw = skipped();
                        slot.ready = true;
                    }
                }
                return new Batch(results, failure);
            } finally {
                // 不 cancel Future、不 shutdownNow；退出前等所有已派发任务结算。
                while (!active.isEmpty()) collectOne();
                workers.shutdown();
                for (Slot slot : slots) {
                    String outcome = cancellation.isCancelled() ? "cancelled" : failure != null ? "error" : "skipped";
                    finishWait(slot.admissionWait, outcome);
                    finishWait(slot.workerWait, outcome);
                    finishWait(slot.commitWait, outcome);
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }

        private void start(Slot slot, boolean parallel, ExecutorService workers) {
            finishWait(slot.admissionWait, "success");
            notifySafely(() -> events.onCall(slot.call));
            if (!stopped()) notifySafely(() -> events.onStarted(slot.call));
            try {
                if (slot.planningFailure != null) throw slot.planningFailure;
                if (stopped()) {
                    slot.raw = skipped();
                    slot.ready = true;
                    return;
                }
                // prepare 等待完成后才准备下一项，前置策略永不并发。
                slot.prepared = Objects.requireNonNull(slot.plan.prepare().toCompletableFuture().join(), "prepared");
                collectReady();
                // 前置策略可能改变工具分类；新形成的独占调用先等待已有任务。
                parallel = parallel && safe(slot);
                if (!parallel) {
                    if (!active.isEmpty()) {
                        var barrier = queue(slot, "exclusive_barrier", parent(slot));
                        try {
                            while (!active.isEmpty()) collectOne();
                        } finally {
                            barrier.finish(failure != null ? "error" : cancellation.isCancelled() ? "cancelled" : "success",
                                    failure == null ? null : "TOOL_BATCH_FAILED");
                        }
                    }
                    commitReady();
                }
                if (stopped()) {
                    slot.raw = skipped();
                    slot.ready = true;
                    return;
                }
                exclusive = !parallel;
                active.add(slot);
                slot.workerWait = queue(slot, "worker", parent(slot));
                CompletableFuture.supplyAsync(() -> {
                            finishWait(slot.workerWait, "success");
                            return Objects.requireNonNull(slot.prepared.dispatch().toCompletableFuture().join(), "dispatch result");
                        }, workers)
                        .whenComplete((raw, problem) -> {
                            slot.raw = raw;
                            slot.problem = problem;
                            slot.commitWait = queue(slot, "ordered_commit", parent(slot));
                            slot.ready = true;
                            settled.add(slot);
                        });
            } catch (Throwable problem) {
                ToolTelemetry.failure(slot.workerWait, problem);
                active.remove(slot);
                if (active.isEmpty()) exclusive = false;
                fail(problem);
                slot.raw = unknown();
                slot.ready = true;
            }
        }

        private boolean safe(Slot slot) {
            try { return slot.plan != null && slot.plan.isConcurrencySafe(); }
            catch (RuntimeException invalidClassifier) { return false; }
            catch (Error fatal) { fail(fatal); return false; }
        }

        private boolean stopped() { return failure != null || cancellation.isCancelled(); }

        private void collectReady() {
            Slot slot;
            while ((slot = settled.poll()) != null) collect(slot);
        }

        private void collectOne() {
            for (;;) {
                try { collect(settled.take()); return; }
                catch (InterruptedException problem) {
                    interrupted = true;
                    fail(problem);
                    // Thread.interrupt 不能让尚未结算的写操作被遗弃。
                }
            }
        }

        private void collect(Slot slot) {
            active.remove(slot);
            if (active.isEmpty()) exclusive = false;
            if (slot.problem != null) {
                fail(slot.problem);
                slot.raw = unknown();
            }
            if (slot.raw != null && "TOOL_OUTCOME_UNKNOWN".equals(slot.raw.errorCode()))
                fail(new IllegalStateException("Tool outcome could not be confirmed"));
        }

        private void commitReady() {
            while (committed < next) {
                // 上一项后置策略可能异步等待；及时收取这期间完成的其他执行体。
                collectReady();
                Slot slot = slots.get(committed);
                // 必须先收取通知，才能可靠观察异常并释放并发名额。
                if (!slot.ready || active.contains(slot)) return;
                finishWait(slot.commitWait, cancellation.isCancelled() ? "cancelled" : "success");
                ToolExecutionResult result = slot.raw;
                if (slot.prepared != null) {
                    try { result = Objects.requireNonNull(slot.prepared.complete(result).toCompletableFuture().join(), "final result"); }
                    catch (Throwable problem) { fail(problem); result = unknown(); }
                }
                if ("TOOL_OUTCOME_UNKNOWN".equals(result.errorCode()))
                    fail(new IllegalStateException("Tool outcome could not be confirmed"));
                results.add(result);
                ToolExecutionResult finalResult = result;
                notifySafely(() -> events.onResult(slot.call, finalResult));
                committed++;
            }
        }

        private void notifySafely(Runnable callback) {
            try { callback.run(); }
            catch (Throwable problem) { fail(problem); }
        }

        private IRuntimeTelemetry.Operation parent(Slot slot) {
            try {
                var operation = events.observation(slot.call);
                return operation == null || operation == IRuntimeTelemetry.NONE ? context.observation() : operation;
            } catch (RuntimeException ignored) { return context.observation(); }
        }

        private IRuntimeTelemetry.Operation queue(Slot slot, String reason, IRuntimeTelemetry.Operation parent) {
            return SafeRuntimeTelemetry.child(parent, IRuntimeTelemetry.Kind.TOOL_QUEUE,
                    Map.of("tool.name", slot.call.name(), "tool.call.id", slot.call.id(),
                            "gode.tool.wait.reason", reason, "gode.tool.max_parallel", maxParallel));
        }

        private void finishWait(IRuntimeTelemetry.Operation operation, String outcome) {
            operation.finish(outcome, null);
        }

        private void fail(Throwable problem) {
            while (problem instanceof CompletionException && problem.getCause() != null) problem = problem.getCause();
            if (failure == null || problem instanceof Error) failure = problem;
        }

        private ToolExecutionResult skipped() {
            String code = failure == null ? "TOOL_ABORTED_BEFORE_DISPATCH" : "TOOL_NOT_DISPATCHED";
            return ToolExecutionResult.failure(code, code + ": 未启动工具；本批已取消或前面的调用未能正常结算。");
        }
    }

    private static final class Slot {
        final ToolCallBlock call;
        ToolCallPlan plan;
        ToolCallPlan.Prepared prepared;
        Throwable planningFailure;
        volatile ToolExecutionResult raw;
        volatile Throwable problem;
        volatile boolean ready;
        IRuntimeTelemetry.Operation admissionWait = IRuntimeTelemetry.NONE;
        IRuntimeTelemetry.Operation workerWait = IRuntimeTelemetry.NONE;
        volatile IRuntimeTelemetry.Operation commitWait = IRuntimeTelemetry.NONE;
        Slot(ToolCallBlock call) { this.call = call; }
    }

    private static ToolExecutionResult unknown() {
        return ToolExecutionResult.failure("TOOL_OUTCOME_UNKNOWN",
                "TOOL_OUTCOME_UNKNOWN: 执行结果无法确认，操作可能已生效，请先核实，勿自动重试。");
    }
}
