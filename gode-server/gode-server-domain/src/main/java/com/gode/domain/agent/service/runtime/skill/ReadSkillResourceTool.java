package com.gode.domain.agent.service.runtime.skill;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.skill.SkillSummary;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.*;
import java.util.concurrent.*;

/** 只读当前 Skill 的文本资源；脚本只返回内容，不执行。 */
public final class ReadSkillResourceTool implements RuntimeTool {
    private final SkillRegistry skills;
    private final SessionRuntimeRegistry sessions;
    private final ToolSchema schema;
    public ReadSkillResourceTool(SkillRegistry skills, SessionRuntimeRegistry sessions, ObjectMapper json) {
        this.skills = skills; this.sessions = sessions;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        props.putObject("name").put("type", "string").put("description", "已加载 Skill 的名称");
        props.putObject("path").put("type", "string").put("description", "Skill 内相对文本路径，例如 references/review.md");
        params.putArray("required").add("name").add("path");
        schema = new ToolSchema("read_skill_resource", "按需读取 Skill 中引用的参考文件或脚本文本；不执行脚本、不读任意本机路径。大结果沿用工具附件恢复机制。", params);
    }
    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return true; }
    public boolean isConcurrencySafe(JsonNode args) { return true; }
    public void validateArguments(JsonNode args) {
        if (!args.isObject() || args.size() != 2 || !args.path("name").isTextual() || !SkillSummary.validName(args.path("name").asText())
                || !args.path("path").isTextual()) throw new IllegalArgumentException("需要 name 和相对 path");
        validatePath(args.path("path").asText());
    }
    public static void validatePath(String path) {
        if (path == null || path.isBlank() || path.length() > 500 || path.startsWith("/") || path.contains("\\")
                || path.contains(":") || path.contains("%") || path.indexOf('\0') >= 0
                || Arrays.stream(path.split("/", -1)).anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals("..") || part.equalsIgnoreCase("SKILL.md")))
            throw new IllegalArgumentException("资源必须是 Skill 内的相对路径，不能读取 SKILL.md 或跳出目录");
    }
    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        try {
            String name = args.path("name").asText(), path = args.path("path").asText();
            var resource = skills.readResource(name, path, cancellation);
            var summary = resource.summary();
            boolean permitted = summary.modelInvocable();
            if (!permitted && summary.userInvocable())
                permitted = SkillContextContributor.invoked(sessions.require(context.sessionId()).session(), context.turn(), name);
            if (!permitted) return CompletableFuture.completedFuture(ToolExecutionResult.failure("SKILL_UNAVAILABLE", "当前调用不允许读取此 Skill 的资源。"));
            return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(
                    "<skill_resource name=\"" + name + "\" path=\"" + SkillContentRenderer.escape(path) + "\">\n"
                    + resource.content() + "\n</skill_resource>"))));
        } catch (CancellationException cancelled) { throw cancelled; }
        catch (RuntimeException unavailable) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("SKILL_RESOURCE_UNAVAILABLE", "Skill 资源不存在、不可用或超出读取范围；未执行任何脚本。"));
        }
    }
}
