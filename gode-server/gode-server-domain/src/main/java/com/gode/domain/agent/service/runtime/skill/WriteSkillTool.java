package com.gode.domain.agent.service.runtime.skill;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.skill.SkillFilePath;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import java.util.*;
import java.util.concurrent.*;

/** 读写本地 Skill 包；写入由现有拦截器请求审批，存储接口保证版本检查和原子提交。 */
public final class WriteSkillTool implements RuntimeTool {
    private final ISkillFileStore store;
    private final ObjectMapper json;
    private final ToolSchema schema;
    private final int maxFileBytes;

    public WriteSkillTool(ISkillFileStore store, ObjectMapper json, int maxFileBytes) {
        this.store = Objects.requireNonNull(store); this.json = Objects.requireNonNull(json); this.maxFileBytes = maxFileBytes;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        props.putObject("action").put("type", "string").putArray("enum").add("get").add("save");
        props.putObject("name").put("type", "string").put("description", "小写连字符 Skill 名称，创建后目录名与 YAML name 必须一致");
        props.putObject("path").put("type", "string").put("description", "包内相对文件路径，主文件为 SKILL.md，参考文件如 references/checklist.md");
        props.putObject("content").put("type", "string").put("description", "save 时必填：完整 UTF-8 文本，SKILL.md 包含 YAML name/description 头及正文");
        props.putObject("baseVersion").put("type", "string").put("description", "save 时必填：get 返回的 version，新文件为 missing，不得编造或强制覆盖");
        params.putArray("required").add("action").add("name").add("path");
        schema = new ToolSchema("write_skill", "按用户要求创建或修改本地 Skill 指令及参考资料。先 get 获取原文/version，再 save 完整文件；"
                + "先保存 SKILL.md，再逐个保存需要的参考文件。SKILL.md 必须有 YAML name/description，name 与参数一致，正文不能为空。"
                + "保存后下次模型请求自动发现，使用前通过 skill 重新加载。此工具只写文本、不执行脚本、不安装界面插件。"
                + "conflict 时重新读取并核对差异，不自动覆盖；结果不确定时先 get 核实，不盲目重试。仅管理本地标准目录包，不修改内置或平铺文件。", params);
    }

    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return true; }
    public boolean isConcurrencySafe(JsonNode args) { return args.path("action").asText().equals("get"); }

    public void validateArguments(JsonNode args) {
        if (!args.isObject()) throw new IllegalArgumentException("参数必须为对象");
        args.fieldNames().forEachRemaining(field -> {
            if (!Set.of("action", "name", "path", "content", "baseVersion").contains(field))
                throw new IllegalArgumentException("未知 Skill 写入参数");
        });
        if (!args.path("action").isTextual() || !Set.of("get", "save").contains(args.path("action").asText())
                || !args.path("name").isTextual() || !args.path("path").isTextual())
            throw new IllegalArgumentException("需要 action、name 和 path");
        SkillFilePath.validate(args.path("name").asText(), args.path("path").asText());
        if (args.path("action").asText().equals("save")) {
            if (!args.path("content").isTextual() || args.path("content").asText().length() > maxFileBytes
                    || !args.path("baseVersion").isTextual() || !args.path("baseVersion").asText().matches("missing|[a-f0-9]{64}"))
                throw new IllegalArgumentException("save 需要完整 content 及读取到的 baseVersion，文件不能超过字节预算");
        } else if (args.has("content") || args.has("baseVersion")) throw new IllegalArgumentException("get 不接受写入字段");
    }

    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        try {
            String name = args.path("name").asText(), path = args.path("path").asText();
            boolean save = args.path("action").asText().equals("save");
            var file = save ? store.save(name, path, args.path("content").asText(), args.path("baseVersion").asText(), cancellation)
                    : store.read(name, path, cancellation);
            var result = json.createObjectNode().put("status", save ? "saved" : file.exists() ? "found" : "missing")
                    .put("name", name).put("path", path).put("exists", file.exists()).put("version", file.version());
            if (!save) result.put("content", file.content());
            else result.put("message", "文件已保存；下一次模型请求重新发现目录，正文使用前请重新加载，脚本未执行。");
            return CompletableFuture.completedFuture(ToolExecutionResult.success(List.of(new TextBlock(result.toString()))));
        } catch (CancellationException cancelled) { throw cancelled; }
        catch (SkillStorageException failed) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure(failed.code(), failed.getMessage()));
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(ToolExecutionResult.failure("SKILL_INVALID_FILE", invalid.getMessage()));
        }
        // 未预料的存储故障交给通用运行层标记结果不确定，避免错误地鼓励重试写入。
    }
}
