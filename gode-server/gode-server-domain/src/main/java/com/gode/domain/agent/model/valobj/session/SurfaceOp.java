package com.gode.domain.agent.model.valobj.session;

/**
 * 一条消息事件如何改变模型可见历史。
 */
public sealed interface SurfaceOp
        permits SurfaceOp.Append, SurfaceOp.Replace {

    /**
     * 将当前事件产生的消息追加到可见历史末尾。
     */
    record Append() implements SurfaceOp {
    }

    /**
     * 用当前事件产生的消息，替换指定的可见历史区域。
     * 区域顺序由当前可见历史中的位置决定，不由事件序号的大小决定。
     *
     * @param startSeq 区域起点的事件序号，包含该事件
     * @param endSeq   区域终点的事件序号，包含该事件
     */
    record Replace(
            long startSeq,
            long endSeq
    ) implements SurfaceOp {

        public Replace {
            if (startSeq < 0) {
                throw new IllegalArgumentException(
                        "startSeq must not be negative"
                );
            }

            if (endSeq < 0) {
                throw new IllegalArgumentException(
                        "endSeq must not be negative"
                );
            }
        }
    }
}
