package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.SummarizationInput;
import com.gode.domain.agent.model.valobj.context.SummaryResult;
import com.gode.domain.agent.model.valobj.context.TokenMeasurement;
import com.gode.domain.agent.model.valobj.context.TokenSurfaceNode;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.session.SessionSurface;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 两阶段提交摘要检查点：先准备输入，模型生成结束后再校验并写入。
 * 使用整份可见历史不变的策略；记录压缩生命周期，但不调用模型。
 */
public final class SummaryCheckpointCommitter {

    private final ContextTokenMeter meter;

    private final SummarizationInputBuilder inputBuilder =
            new SummarizationInputBuilder();

    private final SummaryCheckpointBuilder checkpointBuilder;

    public SummaryCheckpointCommitter(HeuristicTokenEstimator estimator) {
        Objects.requireNonNull(estimator, "estimator");
        meter = new ContextTokenMeter(estimator);
        checkpointBuilder = new SummaryCheckpointBuilder(estimator);
    }

    /**
     * 在模型调用之前准备并追加 compaction/start。
     * 计量结果、区域必须来自传入的同一个会话。
     * 同时重新计量，拒绝过期目录或不同计量规则产生的结果。
     * 返回后须调用 commit 或 fail 结束本次尝试。
     */
    public PreparedCompaction prepare(
            SessionLog session,
            TokenMeasurement measurement,
            CompactionRange range,
            List<ToolSchema> tools
    ) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(measurement, "measurement");
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(tools, "tools");

        List<ToolSchema> toolSnapshot = List.copyOf(tools);

        // SessionLog 的 append 使用同一个对象锁；锁内的快照保持一致。
        synchronized (session) {
            TokenMeasurement current = meter.measure(session, toolSnapshot);

            if (!current.equals(measurement)) {
                throw new IllegalStateException(
                        "Token measurement does not match the current session"
                );
            }

            SummarizationInput input = inputBuilder.build(
                    session,
                    range,
                    current.logRevision(),
                    toolSnapshot
            );

            List<Long> visibleSeqs = current.nodes().stream()
                    .map(TokenSurfaceNode::seq)
                    .toList();
            int startIndex = visibleSeqs.indexOf(range.startSeq());
            int endIndex = visibleSeqs.indexOf(range.endSeq());
            List<Long> shadowedSeqs = List.copyOf(
                    visibleSeqs.subList(startIndex, endIndex + 1)
            );
            long shadowedTokens = 0;
            for (int i = startIndex; i <= endIndex; i++) {
                shadowedTokens = Math.addExact(
                        shadowedTokens,
                        current.nodes().get(i).tokens()
                );
            }

            String compactionId = UUID.randomUUID().toString();
            SessionEventData.CompactionStart start =
                    new SessionEventData.CompactionStart(
                            compactionId, range, shadowedSeqs, shadowedTokens
                    );
            PreparedCompaction prepared = new PreparedCompaction(
                    this,
                    session,
                    current,
                    range,
                    input,
                    compactionId,
                    shadowedSeqs,
                    shadowedTokens
            );
            session.append(start);
            return prepared;
        }
    }

    /**
     * 模型生成结束后调用。摘要记录、Replace、成功结束事件整批校验写入。
     * 成功后不能重复提交同一准备结果，因为可见历史已发生变化。
     * 取消在提交前检查；已完成的写入不会因之后取消而撤回。
     */
    public SessionEvent commit(
            PreparedCompaction prepared,
            SummaryResult summary,
            CancellationToken cancellation
    ) {
        Objects.requireNonNull(prepared, "prepared");
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(cancellation, "cancellation");

        requireOwner(prepared);

        cancellation.throwIfCancelled();

        // 纯内存构造及长度检查不必占用会话锁。
        Message.User checkpoint = checkpointBuilder.build(
                summary,
                prepared.measurement,
                prepared.range
        );

        SessionLog session = prepared.session;

        synchronized (session) {
            if (prepared.closed) {
                throw new IllegalStateException("Compaction has already ended");
            }
            cancellation.throwIfCancelled();

            List<Long> currentSurface =
                    SessionSurface.derive(session.events());

            List<Long> expectedSurface = prepared.measurement.nodes().stream()
                    .map(TokenSurfaceNode::seq)
                    .toList();

            // 日志只能追加：相同可见 seq 仍指向原来的不可变消息。
            // 不比较日志长度，因此新增运行标记不会导致误拒绝。
            if (!currentSurface.equals(expectedSurface)) {
                throw new IllegalStateException(
                        "Session surface changed during summarization"
                );
            }

            cancellation.throwIfCancelled();

            // 校验和写入持有同一个锁，其他线程不能在二者之间追加。
            // SessionLog.append 还会重新校验替换范围与工具配对边界。
            List<SessionEvent> committed = session.appendBatch(List.of(
                    new SessionLog.AppendRequest(
                            new SessionEventData.CompactionSummary(
                                    prepared.compactionId,
                                    prepared.range,
                                    prepared.shadowedSeqs,
                                    prepared.shadowedTokens,
                                    summary
                            ),
                            null
                    ),
                    new SessionLog.AppendRequest(
                            new SessionEventData.UserMessage(checkpoint),
                            new SurfaceOp.Replace(
                                    prepared.range.startSeq(),
                                    prepared.range.endSeq()
                            )
                    ),
                    new SessionLog.AppendRequest(
                            new SessionEventData.CompactionEnd(
                                    prepared.compactionId,
                                    SessionEventData.CompactionEnd.Status.SUCCESS,
                                    null,
                                    null
                            ),
                            null
                    )
            ));
            prepared.closed = true;
            return committed.get(1);
        }
    }

    /**
     * 关闭失败或取消的尝试，不改写模型可见历史。
     * 幂等：已成功或已关闭的尝试不会追加第二个结束事件。
     */
    public void fail(PreparedCompaction prepared, Throwable failure) {
        Objects.requireNonNull(prepared, "prepared");
        Objects.requireNonNull(failure, "failure");
        requireOwner(prepared);

        Throwable cause = failure;
        while ((cause instanceof CompletionException
                || cause instanceof ExecutionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }

        String code = cause.getClass().getSimpleName();
        if (code.isBlank()) {
            code = cause.getClass().getName();
        }
        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            message = code;
        }

        synchronized (prepared.session) {
            if (prepared.closed) {
                return;
            }

            prepared.session.append(new SessionEventData.CompactionEnd(
                    prepared.compactionId,
                    cause instanceof CancellationException
                            ? SessionEventData.CompactionEnd.Status.CANCELLED
                            : SessionEventData.CompactionEnd.Status.FAILED,
                    code,
                    message
            ));
            prepared.closed = true;
        }
    }

    private void requireOwner(PreparedCompaction prepared) {
        if (prepared.owner != this) {
            throw new IllegalArgumentException(
                    "Prepared compaction belongs to another committer"
            );
        }
    }

    /**
     * 绑定具体会话和本次提交器的准备快照，只能由 prepare 创建。
     * 调用方只需把 input 交给摘要生成器，不需要持有会话锁。
     */
    public static final class PreparedCompaction {

        private final SummaryCheckpointCommitter owner;
        private final SessionLog session;
        private final TokenMeasurement measurement;
        private final CompactionRange range;
        private final SummarizationInput input;
        private final String compactionId;
        private final List<Long> shadowedSeqs;
        private final long shadowedTokens;

        /** 由 session 对象锁保护。 */
        private boolean closed;

        private PreparedCompaction(
                SummaryCheckpointCommitter owner,
                SessionLog session,
                TokenMeasurement measurement,
                CompactionRange range,
                SummarizationInput input,
                String compactionId,
                List<Long> shadowedSeqs,
                long shadowedTokens
        ) {
            this.owner = owner;
            this.session = session;
            this.measurement = measurement;
            this.range = range;
            this.input = input;
            this.compactionId = compactionId;
            this.shadowedSeqs = shadowedSeqs;
            this.shadowedTokens = shadowedTokens;
        }

        public SummarizationInput input() {
            return input;
        }

        public String compactionId() {
            return compactionId;
        }
    }
}
