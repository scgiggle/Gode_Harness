package com.gode.infrastructure.adapter.learning.tool;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.learning.adapter.port.ILearningAccountPort;
import com.gode.domain.learning.mistake.model.MistakeDraft;
import com.gode.domain.learning.mistake.service.MistakeBookService;
import java.util.*;
import java.util.concurrent.*;

/** 业务工具只转换协议，错题规则由领域服务维护。 */
public final class MistakeBookTool implements RuntimeTool {
    @Override public boolean isConcurrencySafe(com.fasterxml.jackson.databind.JsonNode args) { return java.util.Set.of("list", "get").contains(args.path("action").asText()); }
    private final MistakeBookService service;
    private final ILearningAccountPort accounts;
    private final ObjectMapper json;
    private final ToolSchema schema;
    public MistakeBookTool(MistakeBookService service, ILearningAccountPort accounts, ObjectMapper json) {
        this.service = service; this.accounts = accounts; this.json = json;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        var actions = props.putObject("action").put("type", "string").putArray("enum");
        List.of("list", "get", "save", "mark_unmastered", "mark_mastered", "delete").forEach(actions::add);
        props.putObject("id").put("type", "string").put("description", "读取到的错题ID，get/mark_unmastered/mark_mastered/delete必填");
        props.putObject("status").put("type", "string").putArray("enum").add("").add("pending").add("mastered");
        props.putObject("keyword").put("type", "string"); props.putObject("offset").put("type", "integer").put("minimum", 0);
        var draft = props.putObject("draft").put("type", "object").put("additionalProperties", false);
        var fields = draft.putObject("properties");
        for (String name : List.of("problemSlug", "problemId", "title", "difficulty", "errorSummary", "failReason", "failCase", "analysis", "actionPlan", "code", "language", "submissionId"))
            fields.putObject(name).put("type", "string");
        fields.putObject("tags").put("type", "array").putObject("items").put("type", "string");
        draft.putArray("required").add("problemSlug").add("title").add("difficulty").add("errorSummary");
        params.putArray("required").add("action");
        schema = new ToolSchema("mistake_book", "管理本地错题本：list/get查询与复盘历史，save收录或追加本次复盘，mark_unmastered标记未掌握，mark_mastered标记已掌握，delete删除。"
                + "同账号同题合并，每次保存追加复盘并回到未掌握。仅用户要求时写入或删除；分析失败原因后可整理draft，但不要编造提交记录。"
                + "难度为简单/中等/困难；status仅有pending（未掌握）/mastered（已掌握），空字符串查询全部。错题本存在本机，不会作为力扣官方错题本上传。账号由桌面提供，不接收userId。", params);
    }
    @Override public ToolSchema schema() { return schema; }
    @Override public boolean isAvailable(ToolExecutionContext context) { return true; }
    @Override public void validateArguments(JsonNode args) {
        LearningToolSupport.arguments(args, Set.of("action", "id", "status", "keyword", "offset", "draft"));
        if (!Set.of("list", "get", "save", "mark_unmastered", "start_review", "mark_mastered", "delete").contains(args.path("action").asText())) throw new IllegalArgumentException("错题操作错误");
        LearningToolSupport.offset(args);
    }
    @Override public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        try {
            String owner = accounts.owner(context.sessionId()), id = args.path("id").asText();
            Object result = switch (args.path("action").asText()) {
                case "list" -> service.list(owner, args.path("status").asText(""), args.path("keyword").asText(""), LearningToolSupport.offset(args));
                case "get" -> service.get(owner, id, LearningToolSupport.offset(args));
                case "save" -> service.save(owner, json.treeToValue(args.path("draft"), MistakeDraft.class), "agent:" + context.sessionId() + ":" + callId, context.sessionId());
                // 旧会话可能仍携带 start_review，只兼容执行，不再向模型提供该动作。
                case "mark_unmastered", "start_review" -> service.setStatus(owner, id, "pending");
                case "mark_mastered" -> service.setStatus(owner, id, "mastered");
                case "delete" -> { service.delete(owner, id); yield Map.of("deleted", true); }
                default -> throw new IllegalArgumentException("错题操作错误");
            };
            return CompletableFuture.completedFuture(LearningToolSupport.success(json.writeValueAsString(result)));
        } catch (Exception failure) { return CompletableFuture.completedFuture(LearningToolSupport.failure("MISTAKE_OPERATION_FAILED", failure)); }
    }
}
