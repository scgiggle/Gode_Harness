package com.gode.domain.agent.model.valobj.context;

import java.util.Objects;

/**
 * 一个模型目标的上下文压缩预算。
 *
 * @param contextWindow        模型上下文窗口
 * @param reservedOutputTokens 本次模型请求的输出预留
 * @param headroomTokens       额外安全余量
 * @param thresholdRatio       触发比例，范围为 (0, 1]
 * @param retainTokens         近期历史保留预算，不是压缩后总量上限
 */
public record CompactionBudget(
        long contextWindow,
        long reservedOutputTokens,
        long headroomTokens,
        double thresholdRatio,
        long retainTokens
) {

    public CompactionBudget {
        if (contextWindow <= 0) {
            throw new IllegalArgumentException(
                    "contextWindow must be positive"
            );
        }

        if (reservedOutputTokens < 0) {
            throw new IllegalArgumentException(
                    "reservedOutputTokens must not be negative"
            );
        }

        if (headroomTokens < 0) {
            throw new IllegalArgumentException(
                    "headroomTokens must not be negative"
            );
        }

        if (!Double.isFinite(thresholdRatio)
                || thresholdRatio <= 0
                || thresholdRatio > 1) {
            throw new IllegalArgumentException(
                    "thresholdRatio must be in (0, 1]"
            );
        }

        if (retainTokens < 0) {
            throw new IllegalArgumentException(
                    "retainTokens must not be negative"
            );
        }

        long messageBudget = contextWindow - reservedOutputTokens;

        if (messageBudget <= 0) {
            throw new IllegalArgumentException(
                    "Output reservation leaves no message budget"
            );
        }

        if (headroomTokens >= messageBudget) {
            throw new IllegalArgumentException(
                    "Headroom leaves no pressure budget"
            );
        }

        long threshold = calculateThreshold(
                contextWindow,
                reservedOutputTokens,
                headroomTokens,
                thresholdRatio
        );

        if (retainTokens >= threshold) {
            throw new IllegalArgumentException(
                    "retainTokens must be less than thresholdTokens"
            );
        }
    }

    /** 达到该输入估算量时，开始压缩判断。 */
    public long thresholdTokens() {
        return calculateThreshold(
                contextWindow,
                reservedOutputTokens,
                headroomTokens,
                thresholdRatio
        );
    }

    /** 比较输入估算量；输出预留和安全余量已包含在阈值计算中。 */
    public boolean shouldCompact(TokenMeasurement measurement) {
        Objects.requireNonNull(measurement, "measurement");

        return measurement.totalTokens() >= thresholdTokens();
    }

    private static long calculateThreshold(
            long contextWindow,
            long reservedOutputTokens,
            long headroomTokens,
            double thresholdRatio
    ) {
        long ratioThreshold =
                (long) Math.floor(contextWindow * thresholdRatio);

        long pressureBudget =
                contextWindow - reservedOutputTokens - headroomTokens;

        return Math.min(ratioThreshold, pressureBudget);
    }
}
