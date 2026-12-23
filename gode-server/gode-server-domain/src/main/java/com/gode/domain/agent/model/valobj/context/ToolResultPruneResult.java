package com.gode.domain.agent.model.valobj.context;

import java.util.List;

/** 一次会话裁剪的已提交替换及文本码点减少量，对应原版 PruneResult。 */
public record ToolResultPruneResult(
        List<ToolResultPruneEntry> pruned,
        long charsRemoved
) {

    public ToolResultPruneResult(List<ToolResultPruneEntry> pruned) {
        this(pruned, countRemoved(pruned));
    }

    public ToolResultPruneResult {
        pruned = List.copyOf(pruned);
        if (charsRemoved != countRemoved(pruned)) {
            throw new IllegalArgumentException(
                    "charsRemoved must match the committed prune entries"
            );
        }
    }

    private static long countRemoved(List<ToolResultPruneEntry> entries) {
        long total = 0;
        for (ToolResultPruneEntry entry : entries) {
            total = Math.addExact(total, entry.charsRemoved());
        }
        return total;
    }
}
