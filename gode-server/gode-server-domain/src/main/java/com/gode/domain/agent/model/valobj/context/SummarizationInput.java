package com.gode.domain.agent.model.valobj.context;

import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;

import java.util.List;
import java.util.Objects;

/**
 * 摘要生成的输入快照。
 * messages 包含系统头消息（如果有）和待压缩的旧消息，不包含保留的最近消息。
 * 摘要指令由生成器添加；tools 仅提供工具定义背景，不授权执行工具。
 */
public record SummarizationInput(
        List<Message> messages,
        List<ToolSchema> tools
) {

    public SummarizationInput {
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(tools, "tools");

        messages = List.copyOf(messages);
        tools = List.copyOf(tools);
    }
}
