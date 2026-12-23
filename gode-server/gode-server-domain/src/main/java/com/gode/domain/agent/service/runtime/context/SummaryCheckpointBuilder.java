package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.SummaryResult;
import com.gode.domain.agent.model.valobj.context.TokenMeasurement;
import com.gode.domain.agent.model.valobj.context.TokenSurfaceNode;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.MessageSource;
import com.gode.domain.agent.model.valobj.llm.TextBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 构造摘要检查点，并检查它是否降低上下文估算用量。
 * 不读取或修改会话日志。
 */
public final class SummaryCheckpointBuilder {

    private static final String CHECKPOINT_PREAMBLE =
            "This is an automatically generated checkpoint condensing "
                    + "an earlier span of the conversation to free up context. "
                    + "Treat the captured context as established background "
                    + "and build on it without restating it. "
                    + "Continue the task directly from the messages that follow, "
                    + "without acknowledging this checkpoint.";

    private final HeuristicTokenEstimator estimator;

    public SummaryCheckpointBuilder(
            HeuristicTokenEstimator estimator
    ) {
        this.estimator = Objects.requireNonNull(
                estimator,
                "estimator"
        );
    }

    /**
     * measurement 和 range 必须来自准备本次摘要时的同一份历史。
     * estimator 必须与该 measurement 使用相同的计量规则。
     * 此处不检查日志是否变化、系统头保护或工具配对边界；
     * 输入区域须已校验，提交替换前仍须检查源区域的稳定性。
     */
    public Message.User build(
            SummaryResult summary,
            TokenMeasurement measurement,
            CompactionRange range
    ) {
        Objects.requireNonNull(summary, "summary");
        Objects.requireNonNull(measurement, "measurement");
        Objects.requireNonNull(range, "range");

        List<TokenSurfaceNode> nodes = measurement.nodes();

        List<Long> seqs = nodes.stream()
                .map(TokenSurfaceNode::seq)
                .toList();

        int startIndex = seqs.indexOf(range.startSeq());
        int endIndex = seqs.indexOf(range.endSeq());

        if (startIndex < 0 || endIndex < 0) {
            throw new IllegalArgumentException(
                    "Compaction range is not present in the measurement"
            );
        }

        // 按可见位置判断顺序，而不是比较 seq 数值。
        if (startIndex > endIndex) {
            throw new IllegalArgumentException(
                    "Compaction range is reversed in surface order"
            );
        }

        // 只计算被替换的区域，不计算系统头、工具定义或保留尾部。
        long shadowedTokens = 0;

        for (int i = startIndex; i <= endIndex; i++) {
            shadowedTokens = Math.addExact(
                    shadowedTokens,
                    nodes.get(i).tokens()
            );
        }

        List<ContentBlock> content = new ArrayList<>();

        content.add(
                new TextBlock(
                        CHECKPOINT_PREAMBLE
                                + "\n\n<compacted-summary>"
                )
        );

        content.addAll(summary.summary());

        content.add(
                new TextBlock("</compacted-summary>")
        );

        Message.User checkpoint = new Message.User(
                UUID.randomUUID().toString(),
                content,
                new MessageSource.Context(
                        "context-compaction"
                )
        );

        // 必须计算完整检查点，包含包装、内容块和角色开销。
        long checkpointTokens =
                estimator.estimateMessage(checkpoint);

        if (checkpointTokens >= shadowedTokens) {
            throw new IllegalStateException(
                    "Summary checkpoint is not smaller than old history: "
                            + checkpointTokens
                            + " >= "
                            + shadowedTokens
            );
        }

        return checkpoint;
    }
}
