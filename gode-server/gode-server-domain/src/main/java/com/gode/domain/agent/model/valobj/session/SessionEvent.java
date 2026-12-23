package com.gode.domain.agent.model.valobj.session;

import java.time.Instant;
import java.util.Objects;

/**
 * 一条已分配序号的会话事件。
 *
 * @param seq       会话内的事件序号，从 0 开始
 * @param time      事件记录时间
 * @param data      事件数据
 * @param surfaceOp 消息如何进入模型可见历史；非消息事件为 null
 */
public record SessionEvent(
        long seq,
        Instant time,
        SessionEventData data,
        SurfaceOp surfaceOp
) {

    /** 保留原有构造方式：消息事件默认追加，运行事件不进入可见历史。 */
    public SessionEvent(long seq, Instant time, SessionEventData data) {
        this(seq, time, data, defaultSurfaceOp(data));
    }

    public SessionEvent {
        if (seq < 0) {
            throw new IllegalArgumentException("seq must not be negative");
        }

        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(data, "data");

        if (isMessageEvent(data)) {
            Objects.requireNonNull(
                    surfaceOp,
                    "Message events must declare a surface operation"
            );
        } else if (surfaceOp != null) {
            throw new IllegalArgumentException(
                    "Non-message events must not declare a surface operation"
            );
        }

        if (surfaceOp instanceof SurfaceOp.Replace replace
                && (replace.startSeq() >= seq
                || replace.endSeq() >= seq)) {
            throw new IllegalArgumentException(
                    "Replacement boundaries must precede the current event"
            );
        }
    }

    /** 事件类型由数据决定，避免类型和数据不匹配。 */
    public String type() {
        return data.type();
    }

    /** 是否参与模型可见历史；空内容消息仍可拥有可见历史位置。 */
    public boolean isSurfaceEvent() {
        return surfaceOp != null;
    }

    private static SurfaceOp defaultSurfaceOp(SessionEventData data) {
        Objects.requireNonNull(data, "data");
        return isMessageEvent(data) ? new SurfaceOp.Append() : null;
    }

    private static boolean isMessageEvent(SessionEventData data) {
        return data instanceof SessionEventData.SystemMessage
                || data instanceof SessionEventData.DeveloperMessage
                || data instanceof SessionEventData.UserMessage
                || data instanceof SessionEventData.AssistantMessage
                || data instanceof SessionEventData.ToolResult;
    }
}
