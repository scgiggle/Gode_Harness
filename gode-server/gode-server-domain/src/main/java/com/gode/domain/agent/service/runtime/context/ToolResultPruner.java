package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.ToolResultPruneEntry;
import com.gode.domain.agent.model.valobj.context.ToolResultPruneOptions;
import com.gode.domain.agent.model.valobj.context.ToolResultPruneResult;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.session.SessionSurface;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 不调用模型的工具结果内容裁剪器，对应原版的 measureContent / pruneContent。
 * 将所有文本块作为一条逻辑文本保留头尾，非文本块保留原对象及相对顺序。
 * 会话裁剪只扫描当前可见工具结果，追加来源记录及内容替换，保留完整原事件。
 */
public final class ToolResultPruner {

    private final ToolResultPruneOptions options;

    public ToolResultPruner() {
        this(ToolResultPruneOptions.defaults());
    }

    public ToolResultPruner(ToolResultPruneOptions options) {
        this.options = Objects.requireNonNull(options, "options");
    }

    /** 只统计普通文本块的 Unicode 码点；思考块、工具调用块不计入预算。 */
    public long measureContent(List<ContentBlock> blocks) {
        Objects.requireNonNull(blocks, "blocks");

        long chars = 0;
        for (ContentBlock block : blocks) {
            Objects.requireNonNull(block, "block");
            if (block instanceof TextBlock text) {
                chars = Math.addExact(chars, codePointLength(text.text()));
            }
        }
        return chars;
    }

    /**
     * 超出阈值才裁剪，恰好达到阈值时不裁剪。
     * 原版用 null 表示无需裁剪，这里用 Optional.empty()；成功结果为只读列表。
     * 按码点切分不会拆开有效的 UTF-16 代理对，但仍可能拆开组合字符或复合 emoji。
     */
    public Optional<List<ContentBlock>> pruneContent(List<ContentBlock> blocks) {
        List<ContentBlock> snapshot = List.copyOf(
                Objects.requireNonNull(blocks, "blocks")
        );
        long totalChars = measureContent(snapshot);
        if (totalChars <= options.thresholdChars()) {
            return Optional.empty();
        }

        // 区间 [removedStart, removedEnd) 属于待删除的中间文本。
        long removedStart = options.headChars();
        long removedEnd = totalChars - options.tailChars();
        List<ContentBlock> pruned = new ArrayList<>();
        long consumed = 0;
        boolean markerInserted = false;

        for (ContentBlock block : snapshot) {
            if (!(block instanceof TextBlock text)) {
                pruned.add(block);
                continue;
            }

            String value = text.text();
            int blockChars = codePointLength(value);
            long blockStart = consumed;
            long blockEnd = Math.addExact(blockStart, blockChars);

            // 将整体头尾边界映射到当前文本块的码点位置。
            int headEnd = (int) Math.min(
                    blockChars,
                    Math.max(0L, removedStart - blockStart)
            );
            int tailStart = (int) Math.min(
                    blockChars,
                    Math.max(0L, removedEnd - blockStart)
            );
            boolean intersectsRemoved =
                    blockStart < removedEnd && blockEnd > removedStart;
            String marker = intersectsRemoved && !markerInserted
                    ? ToolResultPruneOptions.PRUNE_MARKER
                    : "";
            if (!marker.isEmpty()) {
                markerInserted = true;
            }

            // substring 接收 UTF-16 下标，先把码点位置转换成对应下标。
            String retained = value.substring(0, value.offsetByCodePoints(0, headEnd))
                    + marker
                    + value.substring(value.offsetByCodePoints(0, tailStart));
            if (!retained.isEmpty()) {
                pruned.add(new TextBlock(retained));
            }
            consumed = blockEnd;
        }

        if (!markerInserted) {
            throw new IllegalStateException(
                    "Tool-result prune failed to locate the removed text span"
            );
        }
        long charsAfter = measureContent(pruned);
        if (charsAfter > options.thresholdChars() || charsAfter >= totalChars) {
            throw new IllegalStateException(
                    "Tool-result prune replacement must be smaller and within threshold"
            );
        }
        return Optional.of(List.copyOf(pruned));
    }

    /**
     * 在同一会话锁内扫描可见快照，逐条提交裁剪记录和 tool/result(Replace)。
     * 每一对事件原子校验写入；后续失败或取消不撤回前面已提交的替换。
     * estimator 用于记录原工具结果的估算价格，不参与文本裁剪决策。
     */
    public ToolResultPruneResult pruneSession(
            SessionLog session,
            HeuristicTokenEstimator estimator,
            CancellationToken cancellation
    ) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(estimator, "estimator");
        Objects.requireNonNull(cancellation, "cancellation");

        synchronized (session) {
            cancellation.throwIfCancelled();
            List<SessionEvent> snapshot = session.events();
            List<Long> visibleSeqs = SessionSurface.derive(snapshot);
            List<ToolResultPruneEntry> entries = new ArrayList<>();

            for (long seq : visibleSeqs) {
                cancellation.throwIfCancelled();
                SessionEvent source = snapshot.get(Math.toIntExact(seq));
                if (!(source.data() instanceof SessionEventData.ToolResult original)) {
                    continue;
                }

                Message.ToolResult before = original.message();
                Optional<List<ContentBlock>> content = pruneContent(before.content());
                if (content.isEmpty()) {
                    continue;
                }

                Message.ToolResult after = new Message.ToolResult(
                        before.id(), content.get(), before.source(),
                        before.toolCallId(), before.isError()
                );
                long charsBefore = measureContent(before.content());
                long charsAfter = measureContent(after.content());
                long shadowedTokens = estimator.estimateMessage(before);
                cancellation.throwIfCancelled();

                List<SessionEvent> committed = session.appendBatch(List.of(
                        new SessionLog.AppendRequest(
                                new SessionEventData.CompactionPrune(
                                        new CompactionRange(seq, seq),
                                        List.of(seq), shadowedTokens
                                ),
                                null
                        ),
                        new SessionLog.AppendRequest(
                                new SessionEventData.ToolResult(
                                        original.turn(), original.step(), after
                                ),
                                new SurfaceOp.Replace(seq, seq)
                        )
                ));
                entries.add(new ToolResultPruneEntry(
                        seq, committed.get(1).seq(), before.toolCallId(),
                        charsBefore, charsAfter
                ));
            }

            return new ToolResultPruneResult(entries);
        }
    }

    private static int codePointLength(String text) {
        return text.codePointCount(0, text.length());
    }
}
