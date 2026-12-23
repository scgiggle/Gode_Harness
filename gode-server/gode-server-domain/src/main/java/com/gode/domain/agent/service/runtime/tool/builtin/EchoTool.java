package com.gode.domain.agent.service.runtime.tool.builtin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 将输入文字原样返回的示例工具。
 */
public final class EchoTool implements RuntimeTool {
    @Override public boolean isConcurrencySafe(com.fasterxml.jackson.databind.JsonNode args) { return true; }

    private final ToolSchema schema;

    public EchoTool(ObjectMapper objectMapper) {
        Objects.requireNonNull(objectMapper, "objectMapper");

        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("additionalProperties", false);

        ObjectNode textProperty = parameters
                .putObject("properties")
                .putObject("text");

        textProperty.put("type", "string");
        textProperty.put("description", "需要原样返回的文字");
        textProperty.put("minLength", 1);

        parameters.putArray("required").add("text");

        schema = new ToolSchema(
                "echo",
                "将输入文字原样返回，用于验证工具调用链路",
                parameters
        );
    }

    @Override
    public ToolSchema schema() {
        return schema;
    }

    @Override
    public boolean isAvailable(ToolExecutionContext context) {
        Objects.requireNonNull(context, "context");

        // 示例工具没有外部副作用，允许所有有效上下文使用。
        // 敏感业务工具应在这里实现具体访问限制。
        return true;
    }

    @Override
    public void validateArguments(JsonNode arguments) {
        Objects.requireNonNull(arguments, "arguments");

        if (!arguments.isObject()) {
            throw new IllegalArgumentException(
                    "Arguments must be a JSON object"
            );
        }

        JsonNode text = arguments.get("text");

        if (text == null || !text.isTextual()) {
            throw new IllegalArgumentException(
                    "text is required and must be a string"
            );
        }

        if (text.textValue().isBlank()) {
            throw new IllegalArgumentException(
                    "text must not be blank"
            );
        }

        if (arguments.size() != 1) {
            throw new IllegalArgumentException(
                    "Only the text property is allowed"
            );
        }
    }

    @Override
    public CompletionStage<ToolExecutionResult> execute(
            String callId,
            JsonNode arguments,
            ToolExecutionContext context,
            CancellationToken cancellation
    ) {
        cancellation.throwIfCancelled();

        String text = arguments.get("text").textValue();

        return CompletableFuture.completedFuture(
                ToolExecutionResult.success(
                        List.of(new TextBlock(text))
                )
        );
    }
}
