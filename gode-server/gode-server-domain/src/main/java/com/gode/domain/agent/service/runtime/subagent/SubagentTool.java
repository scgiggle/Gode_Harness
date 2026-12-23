package com.gode.domain.agent.service.runtime.subagent;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.agent.service.runtime.subagent.structured.StructuredOutputSchema;
import java.util.*;
import java.util.concurrent.*;

/** One managed activation interface; ownership always comes from the trusted tool context. */
public final class SubagentTool implements RuntimeTool {
    private final SubagentService service;
    private final ObjectMapper json;
    private final ToolSchema schema;
    public SubagentTool(SubagentService service, ObjectMapper json) {
        this.service = service; this.json = json;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        var actions = props.putObject("action").put("type", "string").putArray("enum");
        List.of("spawn", "wait", "list", "send", "cancel").forEach(actions::add);
        var profiles = props.putObject("profile").put("type", "string").putArray("enum");
        service.profileIds().forEach(profiles::add);
        props.putObject("taskId").put("type", "string");
        props.putObject("task").put("type", "string").put("maxLength", 48000);
        props.putObject("outputSchema").put("type", "object").put("description",
                "可选的本次子任务结果 JSON Schema，根 type 必须为 object。仅 spawn 或结束后 send 可用。"
                        + "支持 properties/required/additionalProperties(布尔)、items、enum/const、长度/数量/数值上下界；不支持 $ref、组合或正则。"
                        + "子 Agent 必须调用 structured_output 提交，成功结果在 structured 字段；省略则返回普通文本。");
        params.putArray("required").add("action");
        schema = new ToolSchema("subagent", "把独立分析委派给子 Agent。spawn 立即返回 taskId；spawn 创建的子 Agent 从空上下文开始，看不到本会话，"
                + "必须在 task 中提供完整题目、代码和目标。简单问题优先直接处理；用户明确要求或任务确实需要独立分析时再派发。"
                + "多个独立 spawn 尽量在同一步提出；无需中间进度时，直接 wait，避免反复 list 轮询。wait 获取最终状态和回答；list 查看任务；"
                + "send 向运行中的子任务追加消息，或在已完成子会话继续；cancel 请求取消。完成结果会在下一步骤边界通知。"
                + "wait/list/send/cancel 同样管理 fork_agent 创建的任务。需要继承上一轮及更早历史时，使用 fork_agent 创建。"
                + "spawn 或继续已结束任务时，可用 outputSchema 指定本次执行的结构化结果格式。"
                + "子任务未完成时不要声称完成；失败结果不可当作成功。不能授予额外权限或修改模型地址。", params);
    }
    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return service.isBound(context.sessionId()); }
    public boolean isConcurrencySafe(JsonNode args) { return Set.of("spawn", "wait", "list").contains(args.path("action").asText()); }
    public void validateArguments(JsonNode args) {
        if (!args.isObject() || !args.path("action").isTextual()) throw new IllegalArgumentException("需要 action");
        String action = args.path("action").asText();
        Set<String> fields = switch (action) {
            case "spawn" -> Set.of("action", "profile", "task");
            case "send" -> Set.of("action", "taskId", "task");
            case "wait", "cancel" -> Set.of("action", "taskId");
            case "list" -> Set.of("action");
            default -> throw new IllegalArgumentException("未知 subagent action");
        };
        boolean schema = args.has("outputSchema");
        if (schema && !Set.of("spawn", "send").contains(action)) throw new IllegalArgumentException("此操作不支持 outputSchema");
        if (args.size() != fields.size() + (schema ? 1 : 0)) throw new IllegalArgumentException("子任务参数数量不正确");
        for (String field : fields) if (!args.path(field).isTextual() || args.path(field).asText().isBlank())
            throw new IllegalArgumentException("缺少子任务参数: " + field);
        if (schema) new StructuredOutputSchema(args.get("outputSchema"));
        if (args.has("task") && args.path("task").asText().length() > 48000) throw new IllegalArgumentException("子任务资料过长");
        if (args.has("taskId")) UUID.fromString(args.path("taskId").asText());
        if (action.equals("spawn") && !service.profileIds().contains(args.path("profile").asText()))
            throw new IllegalArgumentException("未知子 Agent profile");
    }
    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        try {
            validateArguments(args);
            String session = context.sessionId(), id = args.path("taskId").asText();
            if (args.path("action").asText().equals("wait")) return service.await(session, id).thenApply(this::result);
            Object value = switch (args.path("action").asText()) {
                case "spawn" -> service.spawn(session, args.path("profile").asText(), args.path("task").asText(), args.get("outputSchema"), context.observation().reference(), callId);
                case "send" -> service.send(session, id, args.path("task").asText(), args.get("outputSchema"), context.observation().reference(), callId);
                case "cancel" -> service.cancel(session, id);
                case "list" -> service.list(session);
                default -> throw new IllegalArgumentException("未知 action");
            };
            return CompletableFuture.completedFuture(result(value));
        } catch (IllegalArgumentException | IllegalStateException failure) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("SUBAGENT_REJECTED", failure.getMessage()));
        }
    }
    private ToolExecutionResult result(Object value) {
        return ToolExecutionResult.success(List.of(new TextBlock(json.valueToTree(value).toString())));
    }
}
