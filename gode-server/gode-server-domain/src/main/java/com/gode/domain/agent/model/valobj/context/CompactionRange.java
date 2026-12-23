package com.gode.domain.agent.model.valobj.context;

/**
 * 待压缩的可见历史区域，包含两个端点。
 * 顺序按当前可见位置判断，不按事件序号大小判断。
 */
public record CompactionRange(
        long startSeq,
        long endSeq
) {

    public CompactionRange {
        if (startSeq < 0 || endSeq < 0) {
            throw new IllegalArgumentException(
                    "Range sequences must not be negative"
            );
        }
    }
}
