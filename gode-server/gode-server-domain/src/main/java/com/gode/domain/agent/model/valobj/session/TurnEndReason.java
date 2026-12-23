package com.gode.domain.agent.model.valobj.session;

import java.util.Objects;

/**
 * 一轮任务结束的原因。
 */
public sealed interface TurnEndReason
        permits TurnEndReason.Completed,
                TurnEndReason.Aborted,
                TurnEndReason.Blocked,
                TurnEndReason.Error,
                TurnEndReason.MaxTokens,
                TurnEndReason.Interrupted,
                TurnEndReason.Forked {

    String kind();

    /** 正常完成。 */
    record Completed() implements TurnEndReason {

        @Override
        public String kind() {
            return "completed";
        }
    }

    /**
     * 主动取消。
     *
     * @param cause  取消来源
     * @param detail 补充说明，没有时传空字符串
     */
    record Aborted(
            CancelCause cause,
            String detail
    ) implements TurnEndReason {

        public Aborted {
            Objects.requireNonNull(cause, "cause");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public String kind() {
            return "aborted";
        }
    }

    /** 被运行策略阻止继续执行。 */
    record Blocked() implements TurnEndReason {

        @Override
        public String kind() {
            return "blocked";
        }
    }

    /**
     * 执行失败。
     *
     * @param code    稳定的错误分类，例如 AUTH、RATE_LIMIT、UNKNOWN
     * @param message 错误说明
     */
    record Error(
            String code,
            String message
    ) implements TurnEndReason {

        public Error {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(message, "message");

            if (code.isBlank()) {
                throw new IllegalArgumentException("code must not be blank");
            }
        }

        @Override
        public String kind() {
            return "error";
        }
    }

    /** 本轮至少有一个步骤触及模型输出 token 上限。 */
    record MaxTokens() implements TurnEndReason {

        @Override
        public String kind() {
            return "max-tokens";
        }
    }

    /** 恢复时发现上一轮没有正常结束，补记中断。 */
    record Interrupted() implements TurnEndReason {

        @Override
        public String kind() {
            return "interrupted";
        }
    }

    /** 复制会话历史时，在新会话中关闭继承来的未结束轮次。 */
    record Forked() implements TurnEndReason {

        @Override
        public String kind() {
            return "forked";
        }
    }

    /** 主动取消的来源。 */
    enum CancelCause {

        /** 用户点击停止。 */
        USER,

        /** 父 Agent 取消子 Agent。 */
        PARENT,

        /** 扩展点或运行策略发起取消。 */
        HOOK,

        /** Agent 被释放。 */
        DISPOSED
    }
}
