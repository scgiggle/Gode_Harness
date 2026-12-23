package com.gode.domain.learning.mistake.model;

import java.util.List;

/** 同账号同题唯一的错题主记录；复盘正文单独保存。 */
public record MistakeEntry(String id, String owner, String problemSlug, String problemId,
        String title, String difficulty, List<String> tags, String errorSummary, String status,
        int reviewCount, String nextReviewAt, String createdAt, String updatedAt) {
    public static final String PENDING = "pending", MASTERED = "mastered";
    public MistakeEntry {
        // 兼容旧数据库的复习中记录，读取后统一为未掌握，无需丢弃复盘历史。
        if ("reviewing".equals(status)) status = PENDING;
        if (!validStatus(status)) throw new IllegalArgumentException("错题状态错误");
    }
    public static boolean validStatus(String status) { return PENDING.equals(status) || MASTERED.equals(status); }
}
