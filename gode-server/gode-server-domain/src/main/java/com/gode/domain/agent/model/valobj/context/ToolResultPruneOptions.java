package com.gode.domain.agent.model.valobj.context;

/**
 * 工具结果文本的头尾裁剪预算，与原版 tool-result-pruner 的默认值一致。
 * 长度单位是 Unicode 码点，不是 UTF-16 长度或 Token 数。
 *
 * @param thresholdChars 超过此长度才裁剪
 * @param headChars      所有文本块合计保留的开头长度
 * @param tailChars      所有文本块合计保留的结尾长度
 */
public record ToolResultPruneOptions(
        int thresholdChars,
        int headChars,
        int tailChars
) {

    public static final String PRUNE_MARKER =
            "\n\n[... tool result middle pruned ...]\n\n";

    public ToolResultPruneOptions {
        if (thresholdChars <= 0) {
            throw new IllegalArgumentException(
                    "thresholdChars must be positive"
            );
        }

        if (headChars < 0 || tailChars < 0) {
            throw new IllegalArgumentException(
                    "headChars and tailChars must not be negative"
            );
        }

        int markerChars = PRUNE_MARKER.codePointCount(
                0,
                PRUNE_MARKER.length()
        );
        long emittedChars = (long) headChars + markerChars + tailChars;

        if (emittedChars > thresholdChars) {
            throw new IllegalArgumentException(
                    "headChars + marker + tailChars "
                            + "must not exceed thresholdChars"
            );
        }
    }

    public static ToolResultPruneOptions defaults() {
        return new ToolResultPruneOptions(8192, 4096, 1024);
    }
}
