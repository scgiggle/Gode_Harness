package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 根据事件中的操作，派生当前模型可见的事件序号列表。
 */
public final class SessionSurface {

    private SessionSurface() {
    }

    /**
     * 按日志顺序重放操作，不修改传入的事件快照。
     * 此处只处理可见目录，不检查工具调用与结果的配对。
     *
     * @param events 按追加顺序排列的会话事件快照
     * @return 按模型可见顺序排列的只读事件序号列表
     */
    public static List<Long> derive(List<SessionEvent> events) {
        Objects.requireNonNull(events, "events");

        List<Long> nodes = new ArrayList<>();

        for (SessionEvent event : events) {
            SurfaceOp operation = event.surfaceOp();

            // 运行事件不进入模型可见历史。
            if (operation == null) {
                continue;
            }

            if (operation instanceof SurfaceOp.Append) {
                nodes.add(event.seq());
                continue;
            }

            if (operation instanceof SurfaceOp.Replace replace) {
                replaceRange(nodes, event.seq(), replace);
                continue;
            }

            throw new IllegalStateException(
                    "Unsupported surface operation: " + operation
            );
        }

        return List.copyOf(nodes);
    }

    private static void replaceRange(
            List<Long> nodes,
            long replacementSeq,
            SurfaceOp.Replace operation
    ) {
        int startIndex = nodes.indexOf(operation.startSeq());
        int endIndex = nodes.indexOf(operation.endSeq());

        if (startIndex == -1) {
            throw new IllegalArgumentException(
                    "Replacement start is not visible: "
                            + operation.startSeq()
            );
        }

        if (endIndex == -1) {
            throw new IllegalArgumentException(
                    "Replacement end is not visible: "
                            + operation.endSeq()
            );
        }

        if (startIndex > endIndex) {
            throw new IllegalArgumentException(
                    "Replacement start is after end in the surface"
            );
        }

        // subList 的结束位置不包含在内，所以需要 +1。
        nodes.subList(startIndex, endIndex + 1).clear();

        // 将新消息放到被替换区域的原位置。
        nodes.add(startIndex, replacementSeq);
    }
}
