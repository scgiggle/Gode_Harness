package com.gode.domain.agent.service.runtime.tool.output;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.List;
import java.util.concurrent.*;

/** 只读取本会话已保存的结果，不接收文件路径，也不重新执行原工具。 */
public final class ReadToolResultTool implements RuntimeTool {
    @Override public boolean isConcurrencySafe(com.fasterxml.jackson.databind.JsonNode args) { return true; }
    public static final String NAME = "read_tool_result";
    private final IToolOutputStore store;
    private final int maxCharacters;
    private final ToolSchema schema;
    public ReadToolResultTool(IToolOutputStore store, ObjectMapper json, int maxInlineTokens) {
        this.store = java.util.Objects.requireNonNull(store);
        maxCharacters = maxInlineTokens == 0 ? 4096 : Math.min(4096, (maxInlineTokens - 128) * 2);
        if (maxCharacters <= 0) throw new IllegalArgumentException("读取预算过小");
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        props.putObject("outputId").put("type", "string").put("description", "缩略提示给出的真实结果 ID，不能填路径或其他会话 ID");
        props.putObject("offset").put("type", "integer").put("minimum", 0).put("description", "Unicode 码点偏移，默认 0；下一页使用返回的 nextOffset");
        props.putObject("limit").put("type", "integer").put("minimum", 1).put("maximum", maxCharacters);
        params.putArray("required").add("outputId");
        schema = new ToolSchema(NAME, "按需分页读取当前会话中已保存的超长工具正文。只读，不产生笔记或错题写入。不要一次性遍历所有页；只取解决当前问题所需片段。", params);
    }
    @Override public ToolSchema schema() { return schema; }
    @Override public boolean isAvailable(ToolExecutionContext context) { return true; }
    @Override public void validateArguments(JsonNode args) {
        args.fieldNames().forEachRemaining(key -> { if (!List.of("outputId", "offset", "limit").contains(key)) throw new IllegalArgumentException("不支持的读取参数"); });
        if (!args.path("outputId").isTextual() || !args.path("outputId").asText().matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))
            throw new IllegalArgumentException("需要缩略提示中的真实 outputId");
        if (args.has("offset") && (!args.path("offset").isIntegralNumber() || !args.path("offset").canConvertToInt() || args.path("offset").asInt() < 0))
            throw new IllegalArgumentException("offset 必须为非负整数");
        if (args.has("limit") && (!args.path("limit").isIntegralNumber() || !args.path("limit").canConvertToInt() || args.path("limit").asInt() < 1 || args.path("limit").asInt() > maxCharacters))
            throw new IllegalArgumentException("limit 超出本次允许的读取范围");
    }
    @Override public CompletionStage<ToolExecutionResult> execute(String id, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        try {
            var page = store.readText(context.sessionId(), args.path("outputId").asText(), args.path("offset").asLong(0), args.path("limit").asInt(maxCharacters));
            String header = "tool-output:" + page.outputId() + "\noffset=" + page.offset() + ", nextOffset=" + page.nextOffset()
                    + ", totalCharacters=" + page.totalCharacters() + ", hasMore=" + page.hasMore() + "\n--- 正文片段 ---\n";
            return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(header + page.text()))));
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("TOOL_OUTPUT_UNAVAILABLE", "TOOL_OUTPUT_UNAVAILABLE: 本会话的结果不存在、偏移超限或文件无法读取；不要自动重做写操作。"));
        }
    }
}
