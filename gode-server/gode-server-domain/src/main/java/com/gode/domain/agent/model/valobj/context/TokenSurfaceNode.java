package com.gode.domain.agent.model.valobj.context;

/**
 * 当前可见历史中的一个事件及其消息 Token 估算量。
 */
public record TokenSurfaceNode(
        long seq,
        long tokens
) {

    public TokenSurfaceNode {
        if (seq < 0) {
            throw new IllegalArgumentException(
                    "seq must not be negative"
            );
        }

        if (tokens < 0) {
            throw new IllegalArgumentException(
                    "tokens must not be negative"
            );
        }
    }
}
