package com.gode.domain.agent.model.valobj.interaction;

import java.util.*;

/** 人类答复的持久事实；跳过或取消绝不解释为同意。 */
public record UserQuestionAnswer(Status status, List<Item> answers) {
    public enum Status { ANSWERED, SKIPPED, CANCELLED, UNAVAILABLE }
    public UserQuestionAnswer {
        Objects.requireNonNull(status); answers = List.copyOf(answers);
        if (answers.size() > 3 || (status != Status.ANSWERED && !answers.isEmpty()))
            throw new IllegalArgumentException("答复状态与内容不匹配");
        if (status == Status.ANSWERED && answers.isEmpty()) throw new IllegalArgumentException("请回答问题");
    }
    public record Item(String id, List<String> selected, String custom) {
        public Item {
            if (Objects.requireNonNull(id).isBlank() || id.length() > 80) throw new IllegalArgumentException("答复 id 错误");
            selected = List.copyOf(selected); custom = Objects.requireNonNull(custom).trim();
            if (selected.size() > 6 || selected.stream().anyMatch(label -> label.length() > 120)
                    || new HashSet<>(selected).size() != selected.size() || custom.length() > 4000)
                throw new IllegalArgumentException("答复为空、重复或过长");
        }
    }
    public static UserQuestionAnswer cancelled() { return new UserQuestionAnswer(Status.CANCELLED, List.of()); }
}
