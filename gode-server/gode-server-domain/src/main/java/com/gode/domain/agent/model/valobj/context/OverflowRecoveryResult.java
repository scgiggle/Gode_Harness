package com.gode.domain.agent.model.valobj.context;

/** 服务端超限后的恢复结果；只有日志已替换且输入估算下降，才允许重发。 */
public record OverflowRecoveryResult(
        long tokensBefore,
        long tokensAfter,
        boolean replaced,
        String failureCode
) {
    public OverflowRecoveryResult {
        if (tokensBefore < 0 || tokensAfter < 0) {
            throw new IllegalArgumentException("Token measurements must not be negative");
        }
    }

    public boolean canRetry() {
        return replaced && tokensAfter < tokensBefore;
    }
}
