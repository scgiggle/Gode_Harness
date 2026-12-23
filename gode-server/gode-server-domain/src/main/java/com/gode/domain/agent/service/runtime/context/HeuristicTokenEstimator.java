package com.gode.domain.agent.service.runtime.context;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.ReasoningBlock;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;

import java.util.List;
import java.util.Objects;

/**
 * 固定字符密度的 Token 估算器，不是精确 tokenizer。
 */
public final class HeuristicTokenEstimator {

    private static final int CHARS_PER_TOKEN = 4;

    private static final int BLOCK_OVERHEAD = 4;

    private static final int ROLE_OVERHEAD = 4;

    private final ObjectMapper objectMapper;

    public HeuristicTokenEstimator(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(
                objectMapper,
                "objectMapper"
        );
    }

    /** 按字符密度估算，不包含消息和内容块开销。 */
    public long estimateText(String text) {
        Objects.requireNonNull(text, "text");

        return ((long) text.length() + CHARS_PER_TOKEN - 1)
                / CHARS_PER_TOKEN;
    }

    /** 估算内容块列表，包含每个块的结构开销。 */
    public long estimateContent(List<ContentBlock> blocks) {
        Objects.requireNonNull(blocks, "blocks");

        long total = 0;

        for (ContentBlock block : blocks) {
            Objects.requireNonNull(block, "block");

            if (block instanceof TextBlock text) {
                total += estimateText(text.text())
                        + BLOCK_OVERHEAD;

            } else if (block instanceof ReasoningBlock reasoning) {
                total += estimateText(reasoning.text())
                        + BLOCK_OVERHEAD;

            } else if (block instanceof ToolCallBlock call) {
                total += estimateText(call.name())
                        + estimateText(call.arguments())
                        + BLOCK_OVERHEAD;

            } else {
                throw new IllegalArgumentException(
                        "Unsupported content block: " + block.type()
                );
            }
        }

        return total;
    }

    /** 估算一条模型可见消息。 */
    public long estimateMessage(Message message) {
        Objects.requireNonNull(message, "message");

        if (message instanceof Message.System) {
            return estimateSystemMessage(message);
        }

        return estimateContent(message.content())
                + ROLE_OVERHEAD;
    }

    /** 估算工具定义；没有工具时为 0。 */
    public long estimateTools(List<ToolSchema> tools) {
        Objects.requireNonNull(tools, "tools");

        if (tools.isEmpty()) {
            return 0;
        }

        return estimateText(toJson(tools))
                + BLOCK_OVERHEAD;
    }

    /**
     * 系统提示词按合并后的内容计量，
     * 不重复添加每个文本块的结构开销。
     */
    private long estimateSystemMessage(Message message) {
        if (message.content().isEmpty()) {
            return 0;
        }

        long characters = 0;

        for (ContentBlock block : message.content()) {
            characters += block instanceof TextBlock text
                    ? text.text().length()
                    : toJson(block).length();
        }

        return (characters + CHARS_PER_TOKEN - 1)
                / CHARS_PER_TOKEN
                + ROLE_OVERHEAD;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(
                    "Cannot serialize content for token estimation",
                    failure
            );
        }
    }
}
