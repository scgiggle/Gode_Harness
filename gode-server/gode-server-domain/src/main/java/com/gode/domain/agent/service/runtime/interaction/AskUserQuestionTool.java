package com.gode.domain.agent.service.runtime.interaction;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.interaction.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.*;
import java.util.concurrent.CompletionStage;

/** 参考 dsh tool-ask-user 的阻塞模式；等待真实人类回答，不设隐式默认答案。 */
public final class AskUserQuestionTool implements RuntimeTool {
    private final IUserQuestionPort questions;
    private final ObjectMapper json;
    private final ToolSchema schema;
    public AskUserQuestionTool(IUserQuestionPort questions, ObjectMapper json) {
        this.questions = Objects.requireNonNull(questions); this.json = Objects.requireNonNull(json);
        try {
            schema = new ToolSchema("ask_user_question", "需要用户选择、偏好或缺失信息才能继续时提问，展示选项并等待回答。"
                    + "每次 1 到 3 个简短问题，推荐选项放在前面。用户可自由填写或跳过；跳过不代表同意，不要自行假设答案。"
                    + "明确的信息无需重复询问；此工具不授予写入或执行权限，实际操作仍需遵守审批。", json.readTree("""
                    {"type":"object","additionalProperties":false,"required":["questions"],"properties":{
                      "questions":{"type":"array","minItems":1,"maxItems":3,"items":{
                        "type":"object","additionalProperties":false,"required":["id","question"],"properties":{
                          "id":{"type":"string","minLength":1,"maxLength":80},
                          "question":{"type":"string","minLength":1,"maxLength":1000},
                          "header":{"type":"string","maxLength":60},
                          "multi_select":{"type":"boolean"},
                          "options":{"type":"array","maxItems":6,"items":{"type":"object","additionalProperties":false,
                            "required":["label"],"properties":{"label":{"type":"string","minLength":1,"maxLength":120},
                              "description":{"type":"string","maxLength":500}}}}
                        }}}
                    }}
                    """));
        } catch (java.io.IOException invalid) { throw new IllegalStateException(invalid); }
    }
    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return true; }
    public void validateArguments(JsonNode arguments) { parse(arguments); }
    private static void keys(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw new IllegalArgumentException("问题格式错误");
        node.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) throw new IllegalArgumentException("未知提问字段"); });
    }
    private static String text(JsonNode node, String key, boolean required) {
        if (!node.has(key) && !required) return "";
        if (!node.path(key).isTextual()) throw new IllegalArgumentException("问题字段需要文本");
        return node.path(key).textValue();
    }
    private List<UserQuestionRequest.Item> parse(JsonNode args) {
        keys(args, Set.of("questions"));
        if (!args.path("questions").isArray() || args.path("questions").isEmpty() || args.path("questions").size() > 3)
            throw new IllegalArgumentException("需要 1 到 3 个问题");
        List<UserQuestionRequest.Item> items = new ArrayList<>();
        for (var item : args.path("questions")) {
            keys(item, Set.of("id", "question", "header", "options", "multi_select"));
            if (item.has("multi_select") && !item.path("multi_select").isBoolean()) throw new IllegalArgumentException("多选标识错误");
            List<UserQuestionRequest.Option> options = new ArrayList<>();
            if (item.has("options")) {
                if (!item.path("options").isArray() || item.path("options").size() > 6) throw new IllegalArgumentException("选项格式错误");
                for (var option : item.path("options")) {
                    keys(option, Set.of("label", "description"));
                    options.add(new UserQuestionRequest.Option(text(option, "label", true), text(option, "description", false)));
                }
            }
            items.add(new UserQuestionRequest.Item(text(item, "id", true), text(item, "question", true),
                    text(item, "header", false), options, item.path("multi_select").asBoolean(false)));
        }
        if (items.stream().map(UserQuestionRequest.Item::id).distinct().count() != items.size()) throw new IllegalArgumentException("问题 id 重复");
        return List.copyOf(items);
    }
    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context,
            CancellationToken cancellation) {
        return questions.ask(callId, parse(args), context, cancellation).thenApply(answer -> {
            String guidance = answer.status() == UserQuestionAnswer.Status.ANSWERED ? ""
                    : " 用户未提供答案；不要推断同意，必要信息缺失时说明并等待用户。";
            return ToolExecutionResult.success(List.of(new TextBlock(json.valueToTree(answer).toString() + guidance)));
        });
    }
}
