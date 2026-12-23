package com.gode.domain.agent.model.valobj.interaction;

import java.util.*;

/** 模型提出的信息问题；不授予工具执行权限，与写入审批分离。 */
public record UserQuestionRequest(String id, String callId, List<Item> questions) {
    public UserQuestionRequest {
        UUID.fromString(Objects.requireNonNull(id));
        text(callId, 200, "callId");
        questions = List.copyOf(questions);
        if (questions.isEmpty() || questions.size() > 3) throw new IllegalArgumentException("每次提问需要 1 到 3 个问题");
        if (questions.stream().map(Item::id).distinct().count() != questions.size())
            throw new IllegalArgumentException("问题 id 不可重复");
    }
    public record Option(String label, String description) {
        public Option {
            text(label, 120, "选项");
            description = Objects.requireNonNull(description);
            if (description.length() > 500) throw new IllegalArgumentException("选项说明过长");
        }
    }
    public record Item(String id, String question, String header, List<Option> options, boolean multiSelect) {
        public Item {
            text(id, 80, "问题 id"); text(question, 1000, "问题");
            header = Objects.requireNonNull(header);
            if (header.length() > 60) throw new IllegalArgumentException("标题过长");
            options = List.copyOf(options);
            if (options.size() > 6 || options.stream().map(Option::label).distinct().count() != options.size())
                throw new IllegalArgumentException("最多 6 个不重复的选项");
        }
    }
    private static void text(String value, int max, String field) {
        if (Objects.requireNonNull(value).isBlank() || value.length() > max)
            throw new IllegalArgumentException(field + " 为空或过长");
    }
}
