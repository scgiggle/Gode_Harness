package com.gode.domain.agent.model.valobj.context;

import com.gode.domain.agent.model.valobj.session.SessionEvent;

import java.util.Objects;

/**
 * 一次压缩尝试的正常结果；失败和取消通过异常完成的异步结果表达。
 */
public sealed interface CompactionResult
        permits CompactionResult.Skipped, CompactionResult.Pruned,
                CompactionResult.Compacted {

    /** 跳过时为当前计量，裁剪时为裁剪后计量，摘要时为准备摘要前计量。 */
    TokenMeasurement measurement();

    enum SkipReason {
        BELOW_THRESHOLD,
        NO_COMPACTABLE_RANGE
    }

    /** 未调用摘要模型，也未写入会话日志。 */
    record Skipped(
            TokenMeasurement measurement,
            SkipReason reason
    ) implements CompactionResult {

        public Skipped {
            Objects.requireNonNull(measurement, "measurement");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * 只提交了工具结果裁剪，未调用摘要模型。
     * 可能已低于阈值，也可能仍过长但没有安全的摘要区域。
     */
    record Pruned(
            TokenMeasurement measurement,
            ToolResultPruneResult result
    ) implements CompactionResult {

        public Pruned {
            Objects.requireNonNull(measurement, "measurement");
            Objects.requireNonNull(result, "result");
            if (result.pruned().isEmpty()) {
                throw new IllegalArgumentException(
                        "Pruned result requires a committed replacement"
                );
            }
        }
    }

    /**
     * 已成功写入检查点；不保证剩余上下文已低于触发阈值。
     * checkpoint 是提交器实际返回的日志事件。
     */
    record Compacted(
            TokenMeasurement measurement,
            CompactionRange range,
            SessionEvent checkpoint
    ) implements CompactionResult {

        public Compacted {
            Objects.requireNonNull(measurement, "measurement");
            Objects.requireNonNull(range, "range");
            Objects.requireNonNull(checkpoint, "checkpoint");
        }
    }
}
