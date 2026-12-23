package com.gode.domain.agent.service.runtime.subagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.agent.service.runtime.subagent.structured.StructuredOutputSchema;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Fork 只负责创建；等待、继续、取消仍走统一的 subagent 工具。 */
public final class ForkAgentTool implements RuntimeTool {
    private final SubagentService service;
    private final ObjectMapper json;
    private final ToolSchema schema;

    public ForkAgentTool(SubagentService service, ObjectMapper json) {
        this.service = service;
        this.json = json;
        var parameters = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = parameters.putObject("properties");
        var profiles = properties.putObject("profile").put("type", "string").putArray("enum");
        service.profileIds().forEach(profiles::add);
        properties.putObject("task").put("type", "string").put("minLength", 1).put("maxLength", 48000);
        properties.putObject("outputSchema").put("type", "object").put("description",
                "可选的本次结果 JSON Schema，根 type 为 object。支持 properties/required/additionalProperties(布尔)、items、enum/const、"
                        + "长度/数量/数值上下界；不支持 $ref、组合或正则。子 Agent 必须通过 structured_output 提交，结果在 structured 字段。");
        parameters.putArray("required").add("profile").add("task");
        schema = new ToolSchema("fork_agent",
                "创建继承本会话历史的子 Agent，立即返回 taskId。仅复制截至上一轮结束的历史，"
                        + "不包含当前轮的用户消息、代码或工具结果，首次对话没有可继承历史；"
                        + "请在 task 中明确任务，并补充本轮新增的题目、代码和约束。"
                        + "适合沿用此前讨论深入分析；只需独立资料时使用 subagent/spawn。"
                        + "子会话独立运行、保存和继续，不跟随父会话更新，也不继承额外权限。"
                        + "后续使用 subagent 的 wait/list/send/cancel 管理同一个 taskId，完成后由你汇总。",
                parameters);
    }

    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return service.isBound(context.sessionId()); }
    public boolean isConcurrencySafe(JsonNode arguments) { return true; }

    public void validateArguments(JsonNode arguments) {
        if (!arguments.isObject() || arguments.size() != (arguments.has("outputSchema") ? 3 : 2)) throw new IllegalArgumentException("需要 profile 和 task，可选 outputSchema");
        for (String field : Set.of("profile", "task")) {
            if (!arguments.path(field).isTextual() || arguments.path(field).asText().isBlank())
                throw new IllegalArgumentException("缺少参数: " + field);
        }
        if (!service.profileIds().contains(arguments.path("profile").asText())) throw new IllegalArgumentException("未知子 Agent profile");
        if (arguments.path("task").asText().length() > 48000) throw new IllegalArgumentException("子任务资料过长");
        if (arguments.has("outputSchema")) new StructuredOutputSchema(arguments.get("outputSchema"));
    }

    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode arguments,
            ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        try {
            validateArguments(arguments);
            var child = service.fork(context.sessionId(), arguments.path("profile").asText(), arguments.path("task").asText(), arguments.get("outputSchema"), context.observation().reference(), callId);
            return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(json.valueToTree(child).toString()))));
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("SUBAGENT_REJECTED", failure.getMessage()));
        }
    }
}
