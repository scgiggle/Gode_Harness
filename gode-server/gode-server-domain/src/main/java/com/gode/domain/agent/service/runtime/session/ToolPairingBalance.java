package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;

import java.util.ArrayList;
import java.util.List;

/**
 * 当前模型可见历史中，各个消息边界的工具配对平衡状态。
 * 按调用和结果的数量判断边界，不逐个核对工具调用 ID。
 */
public final class ToolPairingBalance {

    private final List<Long> nodes;

    private final List<Boolean> balancedCuts;

    private ToolPairingBalance(
            List<Long> nodes,
            List<Boolean> balancedCuts
    ) {
        this.nodes = List.copyOf(nodes);
        this.balancedCuts = List.copyOf(balancedCuts);
    }

    /**
     * 从同一份 SessionLog 事件快照构造边界状态。
     * 事件序号必须从 0 连续分配，与快照下标一致。
     * 末尾仍有未返回结果的调用时，保留不平衡状态，不直接拒绝快照。
     */
    public static ToolPairingBalance from(
            List<SessionEvent> events
    ) {
        List<Long> nodes = SessionSurface.derive(events);

        List<Boolean> cuts = new ArrayList<>();

        int pendingCalls = 0;

        // 第一个消息之前，没有任何未完成的调用。
        cuts.add(true);

        for (long seq : nodes) {
            SessionEvent event =
                    events.get(Math.toIntExact(seq));

            pendingCalls = Math.addExact(
                    pendingCalls,
                    eventDelta(event)
            );

            if (pendingCalls < 0) {
                throw new IllegalStateException(
                        "Tool result without an open tool call at seq "
                                + seq
                );
            }

            // 保存当前消息之后的边界状态。
            cuts.add(pendingCalls == 0);
        }

        return new ToolPairingBalance(nodes, cuts);
    }

    /** 指定事件之前，是否没有未完成的工具调用。 */
    public boolean balancedBefore(long seq) {
        return balancedAt(seq, 0);
    }

    /** 指定事件之后，是否没有未完成的工具调用。 */
    public boolean balancedAfter(long seq) {
        return balancedAt(seq, 1);
    }

    private boolean balancedAt(long seq, int offset) {
        int index = nodes.indexOf(seq);

        if (index == -1) {
            throw new IllegalArgumentException(
                    "Event is not visible: " + seq
            );
        }

        return balancedCuts.get(index + offset);
    }

    private static int eventDelta(SessionEvent event) {
        SessionEventData data = event.data();

        if (data instanceof SessionEventData.AssistantMessage assistant) {
            return Math.toIntExact(
                    assistant.message().content().stream()
                            .filter(ToolCallBlock.class::isInstance)
                            .count()
            );
        }

        if (data instanceof SessionEventData.ToolResult) {
            return -1;
        }

        return 0;
    }
}
