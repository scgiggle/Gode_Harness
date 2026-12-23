package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.SummarizationInput;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.session.SessionSurface;
import com.gode.domain.agent.service.runtime.session.ToolPairingBalance;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 从同一份会话快照中构造摘要输入，不修改会话日志。
 */
public final class SummarizationInputBuilder {

    /**
     * 提取系统头和选定旧区域，不添加摘要指令或最近保留的消息。
     * 区域和版本必须来自同一个会话；tools 由调用方提供对应的工具定义。
     * 此处只校验构造输入时的版本，异步生成摘要后仍需校验才能提交替换。
     */
    public SummarizationInput build(
            SessionLog session,
            CompactionRange range,
            long expectedLogRevision,
            List<ToolSchema> tools
    ) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(range, "range");
        Objects.requireNonNull(tools, "tools");

        if (expectedLogRevision < 0) {
            throw new IllegalArgumentException(
                    "expectedLogRevision must not be negative"
            );
        }

        List<ToolSchema> toolSnapshot = List.copyOf(tools);

        // 后续所有历史读取，都基于这一份快照。
        List<SessionEvent> snapshot = session.events();

        // 选择压缩区域后，日志若发生变化，需要重新选择。
        if (snapshot.size() != expectedLogRevision) {
            throw new IllegalStateException(
                    "Session changed before building summarization input"
            );
        }

        List<Long> visibleSeqs = SessionSurface.derive(snapshot);

        // 必须按照可见位置判断顺序，不能比较 seq 的数值大小。
        int startIndex = visibleSeqs.indexOf(range.startSeq());
        int endIndex = visibleSeqs.indexOf(range.endSeq());

        if (startIndex < 0 || endIndex < 0) {
            throw new IllegalArgumentException(
                    "Compaction endpoints must be visible"
            );
        }

        if (startIndex > endIndex) {
            throw new IllegalArgumentException(
                    "Compaction range is reversed in surface order"
            );
        }

        SessionEvent head = snapshot.get(
                Math.toIntExact(visibleSeqs.get(0))
        );

        boolean hasSystemHead =
                head.data() instanceof SessionEventData.SystemMessage;

        // 系统头作为摘要背景保留，不能成为被替换区域的一部分。
        if (hasSystemHead && startIndex == 0) {
            throw new IllegalArgumentException(
                    "Compaction range must not include the system head"
            );
        }

        // 避免只总结工具调用，或者只总结对应的工具结果。
        ToolPairingBalance balance =
                ToolPairingBalance.from(snapshot);

        if (!balance.balancedBefore(range.startSeq())
                || !balance.balancedAfter(range.endSeq())) {
            throw new IllegalArgumentException(
                    "Compaction range splits a tool-call group"
            );
        }

        List<Message> messages = new ArrayList<>();

        // 1. 添加系统头；空系统消息不会产生模型消息。
        if (hasSystemHead) {
            addMessage(messages, head);
        }

        // 2. 按当前可见顺序添加待压缩消息。
        for (int i = startIndex; i <= endIndex; i++) {
            long seq = visibleSeqs.get(i);

            SessionEvent event = snapshot.get(
                    Math.toIntExact(seq)
            );

            addMessage(messages, event);
        }

        return new SummarizationInput(
                messages,
                toolSnapshot
        );
    }

    private static void addMessage(
            List<Message> messages,
            SessionEvent event
    ) {
        Message message = SessionLog.deriveMessage(event.data());

        if (message != null) {
            messages.add(message);
        }
    }
}
