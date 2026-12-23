package com.gode.domain.agent.service.runtime.skill;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.skill.SkillSummary;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.*;
import java.util.concurrent.*;

/** 模型按名称读取 Skill，不能传任意文件路径。 */
public final class LoadSkillTool implements RuntimeTool {
    private final SkillRegistry skills;
    private final ToolSchema schema;
    public LoadSkillTool(SkillRegistry skills, ObjectMapper json) {
        this.skills = skills;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        params.putObject("properties").putObject("name").put("type", "string").put("description", "当前 available_skills 中的准确名称");
        params.putArray("required").add("name");
        schema = new ToolSchema("skill", "按需加载一个 Skill 的完整任务指令。用户点名或任务明确匹配目录描述时，先加载再行动；不会执行脚本或授予新权限。", params);
    }
    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return true; }
    public boolean isConcurrencySafe(JsonNode args) { return true; }
    public void validateArguments(JsonNode args) {
        if (!args.isObject() || args.size() != 1 || !args.path("name").isTextual() || !SkillSummary.validName(args.path("name").asText()))
            throw new IllegalArgumentException("需要准确的 Skill name");
    }
    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        try {
            var definition = skills.load(args.path("name").asText(), cancellation);
            if (definition.isEmpty() || !definition.get().summary().modelInvocable())
                return CompletableFuture.completedFuture(ToolExecutionResult.failure("SKILL_UNAVAILABLE", "Skill 不存在或不允许模型加载，请以最新目录为准。"));
            return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(SkillContentRenderer.render(definition.get())))));
        } catch (CancellationException cancelled) { throw cancelled; }
        catch (RuntimeException unavailable) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("SKILL_UNAVAILABLE", "Skill 无法读取或定义已失效，请检查本地 Skill 文件后重试。"));
        }
    }
}
