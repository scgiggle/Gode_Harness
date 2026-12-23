package com.gode.domain.agent.model.valobj.context;

import java.util.Objects;

/**
 * 一条工具结果完成裁剪并写入日志后的记录，对应原版 PrunedEntry。
 * 只记录已完成的替换，不负责修改会话日志。
 *
 * @param originalSeq    被替换的原工具结果事件序号
 * @param replacementSeq 新追加的裁剪后工具结果事件序号
 * @param callId         新旧结果共同关联的工具调用 ID
 * @param charsBefore    裁剪前普通文本的 Unicode 码点数
 * @param charsAfter     裁剪后普通文本的 Unicode 码点数，包含省略标记
 */
public record ToolResultPruneEntry(
        long originalSeq,
        long replacementSeq,
        String callId,
        long charsBefore,
        long charsAfter
) {

    public ToolResultPruneEntry {
        if (originalSeq < 0) {
            throw new IllegalArgumentException(
                    "originalSeq must not be negative"
            );
        }

        if (replacementSeq <= originalSeq) {
            throw new IllegalArgumentException(
                    "replacementSeq must be greater than originalSeq"
            );
        }

        Objects.requireNonNull(callId, "callId");

        if (callId.isBlank()) {
            throw new IllegalArgumentException(
                    "callId must not be blank"
            );
        }

        if (charsAfter < 0 || charsBefore <= charsAfter) {
            throw new IllegalArgumentException(
                    "Pruned content must be smaller than original content"
            );
        }
    }

    public long charsRemoved() {
        return charsBefore - charsAfter;
    }
}
