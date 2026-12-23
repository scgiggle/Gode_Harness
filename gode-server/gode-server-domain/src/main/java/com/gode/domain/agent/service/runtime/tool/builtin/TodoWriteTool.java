package com.gode.domain.agent.service.runtime.tool.builtin;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.task.TodoItem;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.task.SessionTaskService;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.*;
import java.util.concurrent.*;

/** 本会话的整份任务清单替换工具；默认独占，避免乱序覆盖。 */
public final class TodoWriteTool implements RuntimeTool {
    private final SessionTaskService tasks;
    private final ObjectMapper json;
    private final ToolSchema schema;
    public TodoWriteTool(SessionTaskService tasks, ObjectMapper json) {
        this.tasks = tasks; this.json = json;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var list = params.putObject("properties").putObject("todos").put("type", "array").put("maxItems", 30);
        var item = list.putObject("items").put("type", "object").put("additionalProperties", false);
        item.putArray("required").add("content").add("status");
        var props = item.putObject("properties");
        props.putObject("content").put("type", "string").put("minLength", 1).put("maxLength", 300);
        props.putObject("status").put("type", "string").putArray("enum").add("pending").add("in_progress").add("completed");
        params.putArray("required").add("todos");
        schema = new ToolSchema("todo_write", "维护当前会话的持久任务清单并向用户展示进度。多步骤任务开始前列出具体步骤，执行时更新状态，实际完成后才标 completed。"
                + "简单问答不必使用。每次传完整 todos，整体替换原清单；[] 清空。可以有多个并行进行中的任务，但不要伪造已完成状态。新话题可以替换旧清单。", params);
    }
    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return true; }
    public void validateArguments(JsonNode args) { parse(args); }
    private List<TodoItem> parse(JsonNode args) {
        if (!args.isObject() || args.size() != 1 || !args.path("todos").isArray() || args.path("todos").size() > 30)
            throw new IllegalArgumentException("需要完整 todos 数组，最多 30 项");
        List<TodoItem> items = new ArrayList<>();
        for (JsonNode item : args.path("todos")) {
            if (!item.isObject() || item.size() != 2 || !item.path("content").isTextual() || !item.path("status").isTextual())
                throw new IllegalArgumentException("每项只能包含 content 和 status 字符串");
            items.add(new TodoItem(item.path("content").textValue(), item.path("status").textValue()));
        }
        return TodoItem.snapshot(items);
    }
    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        var todos = tasks.update(context.sessionId(), parse(args), cancellation);
        return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(json.valueToTree(Map.of("todos", todos)).toString()))));
    }
}
