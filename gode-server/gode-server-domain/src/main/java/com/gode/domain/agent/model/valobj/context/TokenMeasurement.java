package com.gode.domain.agent.model.valobj.context;

import java.util.List;
import java.util.Objects;

/**
 * 同一份日志快照对应的上下文输入用量估算。
 *
 * @param logRevision 日志快照的事件数量，不是可见消息数量
 * @param toolsTokens 本次工具定义的 Token 估算量
 * @param nodes       按模型可见顺序排列的消息计量结果
 */
public record TokenMeasurement(
        long logRevision,
        long toolsTokens,
        List<TokenSurfaceNode> nodes
) {

    public TokenMeasurement {
        if (logRevision < 0) {
            throw new IllegalArgumentException(
                    "logRevision must not be negative"
            );
        }

        if (toolsTokens < 0) {
            throw new IllegalArgumentException(
                    "toolsTokens must not be negative"
            );
        }

        Objects.requireNonNull(nodes, "nodes");

        nodes = List.copyOf(nodes);

        for (TokenSurfaceNode node : nodes) {
            if (node.seq() >= logRevision) {
                throw new IllegalArgumentException(
                        "Node must reference an event within the snapshot"
                );
            }
        }
    }

    /** 当前可见消息的 Token 估算总量。 */
    public long surfaceTokens() {
        long total = 0;

        for (TokenSurfaceNode node : nodes) {
            total = Math.addExact(total, node.tokens());
        }

        return total;
    }

    /** 本次输入估算量：可见消息加工具定义，不含输出预留。 */
    public long totalTokens() {
        return Math.addExact(
                surfaceTokens(),
                toolsTokens
        );
    }
}
