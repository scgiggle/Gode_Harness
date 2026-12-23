package com.gode.domain.agent.model.valobj.tool.intercept;

import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import java.util.List;
import java.util.Objects;

/** 执行后仅变换正文/附加上下文，不能将工具失败伪装成成功。 */
public sealed interface PostToolDecision {
    /** content 为 null 表示保留原正文，空列表表示明确清空正文。 */
    record Accept(List<ContentBlock> content, List<Message.User> additionalContexts) implements PostToolDecision {
        public Accept {
            if (content != null) content = List.copyOf(content);
            additionalContexts = List.copyOf(Objects.requireNonNull(additionalContexts, "additionalContexts"));
        }
    }
    /** 阻断结果不会撤销已发生的副作用；只保留这次决策明确提供的上下文。 */
    record Block(List<ContentBlock> feedback, List<Message.User> additionalContexts) implements PostToolDecision {
        public Block {
            feedback = List.copyOf(Objects.requireNonNull(feedback, "feedback"));
            if (feedback.isEmpty()) throw new IllegalArgumentException("Blocked result needs feedback");
            additionalContexts = List.copyOf(Objects.requireNonNull(additionalContexts, "additionalContexts"));
        }
    }

    static PostToolDecision accept() { return new Accept(null, List.of()); }
    static PostToolDecision replaceContent(List<ContentBlock> content) {
        return new Accept(Objects.requireNonNull(content, "content"), List.of());
    }
    static PostToolDecision enrich(List<Message.User> contexts) { return new Accept(null, contexts); }
    static PostToolDecision block(String reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) throw new IllegalArgumentException("Block reason must not be blank");
        return new Block(List.of(new TextBlock(reason)), List.of());
    }
}
