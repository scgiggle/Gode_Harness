package com.gode.domain.agent.model.valobj.llm;

import java.util.Objects;

/**
 * 普通文本内容。
 */
public record TextBlock(String text) implements ContentBlock {

    public TextBlock {
        Objects.requireNonNull(text, "text");
    }

    @Override
    public String type() {
        return "text";
    }
}
