package com.gode.domain.learning.mistake.model;

import java.util.List;

/** 一次复盘的内容，不含账号；归属由可信的桌面会话提供。 */
public record MistakeDraft(String problemSlug, String problemId, String title, String difficulty,
        List<String> tags, String errorSummary, String failReason, String failCase,
        String analysis, String actionPlan, String code, String language, String submissionId) {
    public MistakeDraft {
        problemSlug = required(problemSlug, "problemSlug", 180);
        if (!problemSlug.matches("[a-zA-Z0-9-]+")) throw new IllegalArgumentException("题目链接格式错误");
        problemId = optional(problemId, 64);
        title = required(title, "title", 200);
        difficulty = required(difficulty, "difficulty", 10);
        if (!List.of("简单", "中等", "困难").contains(difficulty)) throw new IllegalArgumentException("题目难度不正确");
        tags = tags == null ? List.of() : List.copyOf(tags);
        if (tags.size() > 30) throw new IllegalArgumentException("标签过多");
        tags.forEach(tag -> required(tag, "tag", 80));
        errorSummary = required(errorSummary, "errorSummary", 2000);
        failReason = optional(failReason, 8000); failCase = optional(failCase, 16000);
        analysis = optional(analysis, 16000); actionPlan = optional(actionPlan, 8000);
        code = optional(code, 50000); language = optional(language, 30); submissionId = optional(submissionId, 64);
    }
    public static String required(String text, String name, int max) {
        String value = optional(text, max);
        if (value.isBlank()) throw new IllegalArgumentException(name + " 不能为空");
        return value;
    }
    private static String optional(String text, int max) {
        if (text == null) return "";
        if (text.length() > max) throw new IllegalArgumentException("内容超过长度限制：" + max);
        return text;
    }
}
