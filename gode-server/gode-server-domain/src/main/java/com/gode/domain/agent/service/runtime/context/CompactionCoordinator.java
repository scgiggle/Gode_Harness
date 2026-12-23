package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.adapter.port.IContextSummarizerPort;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.model.valobj.context.CompactionBudget;
import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.CompactionResult;
import com.gode.domain.agent.model.valobj.context.SummaryResult;
import com.gode.domain.agent.model.valobj.context.TokenMeasurement;
import com.gode.domain.agent.model.valobj.context.ToolResultPruneResult;
import com.gode.domain.agent.model.valobj.context.OverflowRecoveryResult;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;
import com.gode.domain.agent.service.runtime.session.SessionLog;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CancellationException;

/**
 * 单次上下文压缩协调器：计量、判断阈值、可选工具裁剪、重新计量、选区、摘要、提交。
 * 记录压缩生命周期，不接管 Agent Loop，不重试。
 */
public final class CompactionCoordinator implements com.gode.domain.agent.adapter.port.IContextCompaction {

    private final ContextTokenMeter meter;

    private final CompactionRangeSelector selector =
            new CompactionRangeSelector();

    private final SummaryCheckpointCommitter committer;

    private final IContextSummarizerPort summarizer;

    private final HeuristicTokenEstimator estimator;

    private final ToolResultPruner pruner;

    public CompactionCoordinator(
            HeuristicTokenEstimator estimator,
            IContextSummarizerPort summarizer
    ) {
        this(estimator, summarizer, null);
    }

    /** pruner 为 null 时保留原来的纯摘要路径。 */
    public CompactionCoordinator(
            HeuristicTokenEstimator estimator,
            IContextSummarizerPort summarizer,
            ToolResultPruner pruner
    ) {
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        this.summarizer = Objects.requireNonNull(summarizer, "summarizer");
        this.pruner = pruner;
        meter = new ContextTokenMeter(estimator);
        committer = new SummaryCheckpointCommitter(estimator);
    }

    /**
     * 达到压力阈值后才裁剪工具结果，仍过长时至多生成并提交一个摘要。
     * 低于阈值或无安全区域时返回跳过或仅裁剪结果；
     * 生成失败、取消、摘要未缩小或历史变化均保留为异步失败，不伪装成功。
     *
     * <p>摘要生成发生在会话锁外；预算和工具定义由调用方提供。
     * 取消须通过 cancellation 发起，不以取消返回的 Future 代替。
     * 未达到阈值仍可返回跳过，因此本方法不是模型窗口一定足够的保证。</p>
     */
    public CompletionStage<CompactionResult> compactIfNeeded(
            SessionLog session,
            List<ToolSchema> tools,
            CompactionBudget budget,
            CancellationToken cancellation
    ) {
        return compactIfNeeded(session, tools, budget, cancellation, IRuntimeTelemetry.NOOP, IRuntimeTelemetry.NONE);
    }

    @Override public CompletionStage<CompactionResult> compactIfNeeded(SessionLog session, List<ToolSchema> tools,
            CompactionBudget budget, CancellationToken cancellation, IRuntimeTelemetry telemetry,
            IRuntimeTelemetry.Operation parent) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(tools, "tools");
        Objects.requireNonNull(budget, "budget");
        Objects.requireNonNull(cancellation, "cancellation");

        return compact(session, tools, budget, cancellation, false, telemetry, parent);
    }

    /**
     * 服务端已确认超限：绕过本地阈值并以 retain=0 选区，仍保护最新消息及工具组。
     * 摘要失败不抹去已经提交的工具裁剪，是否重试由实际替换及计量结果决定。
     */
    public CompletionStage<OverflowRecoveryResult> recoverOverflow(
            SessionLog session,
            List<ToolSchema> tools,
            CancellationToken cancellation
    ) {
        return recoverOverflow(session, tools, cancellation, IRuntimeTelemetry.NOOP, IRuntimeTelemetry.NONE);
    }

    @Override public CompletionStage<OverflowRecoveryResult> recoverOverflow(SessionLog session, List<ToolSchema> tools,
            CancellationToken cancellation, IRuntimeTelemetry telemetry, IRuntimeTelemetry.Operation parent) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(cancellation, "cancellation");
        List<ToolSchema> snapshot = List.copyOf(tools);
        cancellation.throwIfCancelled();
        TokenMeasurement before;
        synchronized (session) {
            before = meter.measure(session, snapshot);
        }
        return compact(session, snapshot, null, cancellation, true, telemetry, parent)
                .handle((ignored, failure) -> {
                    cancellation.throwIfCancelled();
                    Throwable cause = failure;
                    while (cause instanceof CompletionException && cause.getCause() != null) {
                        cause = cause.getCause();
                    }
                    if (cause instanceof CancellationException cancelled) {
                        throw cancelled;
                    }
                    synchronized (session) {
                        cancellation.throwIfCancelled();
                        TokenMeasurement after = meter.measure(session, snapshot);
                        boolean replaced = session.events().stream()
                                .skip(before.logRevision())
                                .anyMatch(event -> event.surfaceOp() instanceof SurfaceOp.Replace);
                        return new OverflowRecoveryResult(
                                before.totalTokens(), after.totalTokens(), replaced,
                                cause == null ? null : "OVERFLOW_COMPACTION_FAILED"
                        );
                    }
                });
    }

    private CompletionStage<CompactionResult> compact(
            SessionLog session,
            List<ToolSchema> tools,
            CompactionBudget budget,
            CancellationToken cancellation,
            boolean forced,
            IRuntimeTelemetry telemetry,
            IRuntimeTelemetry.Operation parent
    ) {

        try {
            cancellation.throwIfCancelled();
            List<ToolSchema> toolSnapshot = List.copyOf(tools);

            TokenMeasurement measurement;
            CompactionRange range;
            SummaryCheckpointCommitter.PreparedCompaction prepared;

            // 将计量、选区和准备放进同一个临界区，避免中间被其他线程追加。
            synchronized (session) {
                cancellation.throwIfCancelled();
                measurement = meter.measure(session, toolSnapshot);
                observeTokens(parent, "gode.context.tokens_before", measurement.totalTokens());

                if (!forced && !budget.shouldCompact(measurement)) {
                    observeTokens(parent, "gode.context.tokens_after", measurement.totalTokens());
                    return skipped(
                            measurement,
                            CompactionResult.SkipReason.BELOW_THRESHOLD
                    );
                }

                ToolResultPruneResult pruning = pruner == null
                        ? new ToolResultPruneResult(List.of())
                        : pruner.pruneSession(session, estimator, cancellation);
                cancellation.throwIfCancelled();
                if (!pruning.pruned().isEmpty()) {
                    // 新的可见序号和日志版本必须用于后续选区与摘要准备。
                    measurement = meter.measure(session, toolSnapshot);
                    if (!forced && !budget.shouldCompact(measurement)) {
                        observeTokens(parent, "gode.context.tokens_after", measurement.totalTokens());
                        return pruned(measurement, pruning);
                    }
                }

                Optional<CompactionRange> selected = selector.select(
                        session,
                        measurement,
                        forced ? 0 : budget.retainTokens()
                );

                if (selected.isEmpty()) {
                    observeTokens(parent, "gode.context.tokens_after", measurement.totalTokens());
                    if (!pruning.pruned().isEmpty()) {
                        return pruned(measurement, pruning);
                    }
                    return skipped(
                            measurement,
                            CompactionResult.SkipReason.NO_COMPACTABLE_RANGE
                    );
                }

                range = selected.get();
                cancellation.throwIfCancelled();
                prepared = committer.prepare(
                        session,
                        measurement,
                        range,
                        toolSnapshot
                );
            }

            return summarizeAndCommit(prepared, measurement, range, cancellation, telemetry, parent)
                    .thenApply(result -> {
                        // 使用同一工具快照计量实际提交后的可见上下文，不拿旧 measurement 充当压缩后值。
                        // 观察失败不能将已经成功提交的检查点改成执行失败。
                        try {
                            synchronized (session) {
                                observeTokens(parent, "gode.context.tokens_after", meter.measure(session, toolSnapshot).totalTokens());
                            }
                        } catch (RuntimeException ignored) { /* 保留成功结果，未知的后值不伪造。 */ }
                        return result;
                    });
        } catch (RuntimeException failure) {
            // 尚未成功准备摘要，不留下 compaction/start；已提交的裁剪不撤回。
            return failed(failure);
        }
    }

    private static void observeTokens(IRuntimeTelemetry.Operation operation, String name, long tokens) {
        try { operation.attribute(name, tokens); }
        catch (RuntimeException ignored) { /* 监控提供方故障不改变压缩、持久化或重试决策。 */ }
    }

    private CompletionStage<CompactionResult> summarizeAndCommit(
            SummaryCheckpointCommitter.PreparedCompaction prepared,
            TokenMeasurement measurement,
            CompactionRange range,
            CancellationToken cancellation,
            IRuntimeTelemetry telemetry,
            IRuntimeTelemetry.Operation parent
    ) {
        try {
            // 不在 synchronized 内调用模型，即使摘要器同步执行也不会占锁。
            cancellation.throwIfCancelled();
            CompletionStage<SummaryResult> generation = Objects.requireNonNull(
                    summarizer.summarize(prepared.input(), cancellation, telemetry, parent),
                    "summarizer must return a CompletionStage"
            );

            CompletionStage<CompactionResult> result =
                    generation.<CompactionResult>thenApply(summary -> {
                        SessionEvent checkpoint = committer.commit(
                                prepared,
                                summary,
                                cancellation
                        );

                        return new CompactionResult.Compacted(
                                measurement,
                                range,
                                checkpoint
                        );
                    });

            return result.whenComplete((ignored, failure) -> {
                if (failure != null) {
                    closeFailedAttempt(prepared, failure);
                }
            });
        } catch (RuntimeException failure) {
            // 包括摘要器在返回 CompletionStage 前同步抛出的异常。
            closeFailedAttempt(prepared, failure);
            return failed(failure);
        }
    }

    private void closeFailedAttempt(
            SummaryCheckpointCommitter.PreparedCompaction prepared,
            Throwable failure
    ) {
        try {
            committer.fail(prepared, failure);
        } catch (RuntimeException closingFailure) {
            // 保留原始失败，不让记录结束事件的异常覆盖它。
            if (closingFailure != failure) {
                failure.addSuppressed(closingFailure);
            }
        }
    }

    private static CompletionStage<CompactionResult> failed(Throwable failure) {
        return CompletableFuture.<CompactionResult>failedFuture(failure)
                .minimalCompletionStage();
    }

    private static CompletionStage<CompactionResult> skipped(
            TokenMeasurement measurement,
            CompactionResult.SkipReason reason
    ) {
        return CompletableFuture.<CompactionResult>completedFuture(
                new CompactionResult.Skipped(measurement, reason)
        ).minimalCompletionStage();
    }

    private static CompletionStage<CompactionResult> pruned(
            TokenMeasurement measurement,
            ToolResultPruneResult pruning
    ) {
        return CompletableFuture.<CompactionResult>completedFuture(
                new CompactionResult.Pruned(measurement, pruning)
        ).minimalCompletionStage();
    }
}
