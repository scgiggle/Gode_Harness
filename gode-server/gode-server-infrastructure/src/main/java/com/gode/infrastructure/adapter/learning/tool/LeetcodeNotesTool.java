package com.gode.infrastructure.adapter.learning.tool;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.learning.notes.adapter.port.ILeetcodeNotesPort;
import com.gode.domain.learning.notes.adapter.port.NotesOperationException;
import java.util.*;
import java.util.concurrent.*;

/** 笔记工具适配器，实际请求交给桌面端已有的账号和笔记服务。 */
public final class LeetcodeNotesTool implements RuntimeTool {
    @Override public boolean isConcurrencySafe(com.fasterxml.jackson.databind.JsonNode args) { return java.util.Set.of("describe", "list").contains(args.path("action").asText()); }
    private final ILeetcodeNotesPort notes;
    private final ToolSchema schema;
    public LeetcodeNotesTool(ILeetcodeNotesPort notes, ObjectMapper json) {
        this.notes = notes;
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        var props = params.putObject("properties");
        props.putObject("action").put("type", "string").putArray("enum").add("describe").add("list").add("save");
        props.putObject("problemSlug").put("type", "string").put("description", "力扣题目 slug，例如 two-sum；list/save 必填");
        props.putObject("offset").put("type", "integer").put("minimum", 0);
        props.putObject("content").put("type", "string").put("description", "完整 Markdown 原文，save 必填；只保存用户要求的内容");
        props.putObject("noteId").put("type", "string").put("description", "更新时使用 list 返回的真实 ID；省略表示新建");
        props.putObject("baseVersion").put("type", "string").put("description", "更新时必须携带 list 返回的 version，不能编造");
        params.putArray("required").add("action");
        schema = new ToolSchema("leetcode_notes", "读取、新建和修改当前登录力扣账号的个人题目笔记。同题支持多篇。"
                + "仅在用户要求保存/更新时使用 save；先 list，选择用户指定的笔记。新建省略 noteId，更新保留真实 noteId/baseVersion。"
                + "发生 conflict 时展示差异并询问用户如何处理；保存结果不确定时不得自动重试新建。Cookie 由桌面管理，不要求用户粘贴。", params);
    }
    @Override public ToolSchema schema() { return schema; }
    @Override public boolean isAvailable(ToolExecutionContext context) { return true; }
    @Override public long timeoutMs(JsonNode args) { return args.path("action").asText().equals("describe") ? 0 : 60000; }
    @Override public void validateArguments(JsonNode args) {
        LearningToolSupport.arguments(args, Set.of("action", "problemSlug", "offset", "content", "noteId", "baseVersion"));
        String action = args.path("action").asText();
        if (!Set.of("describe", "list", "save").contains(action)) throw new IllegalArgumentException("笔记操作错误");
        if (!action.equals("describe") && (!args.path("problemSlug").isTextual() || !args.path("problemSlug").asText().matches("[A-Za-z0-9-]{1,180}")))
            throw new IllegalArgumentException("需要正确的 problemSlug");
        if (action.equals("save")) {
            if (!args.path("content").isTextual() || args.path("content").asText().length() > 200000) throw new IllegalArgumentException("需要笔记正文，最多200000字符");
            if (args.has("noteId") && (!args.path("noteId").isTextual() || !args.path("baseVersion").asText().matches("[a-f0-9]{64}")))
                throw new IllegalArgumentException("更新必须使用读取到的 noteId 和 baseVersion");
        }
        LearningToolSupport.offset(args);
    }
    @Override public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        if (args.path("action").asText().equals("describe")) return CompletableFuture.completedFuture(LearningToolSupport.success(
                "list: problemSlug,offset；save: problemSlug,content，新建不传noteId，更新传noteId/baseVersion。读取云端实际内容，不读取本地未上传草稿。保存冲突/超时必须如实说明，不可宣称成功。"));
        try {
            return notes.request(context.sessionId(), args, cancellation).handle((result, failure) -> {
                if (failure != null) return failed(failure);
                if (result.path("status").asText().equals("conflict")) return ToolExecutionResult.failure("NOTE_CONFLICT", result.toString());
                return LearningToolSupport.success(result.toString());
            });
        } catch (Exception failure) { return CompletableFuture.completedFuture(failed(failure)); }
    }
    private static ToolExecutionResult failed(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException) && failure.getCause() != null)
            failure = failure.getCause();
        return LearningToolSupport.failure(failure instanceof NotesOperationException notes ? notes.code()
                : failure instanceof CancellationException ? "TOOL_ABORTED" : "NOTES_OPERATION_FAILED", failure);
    }
}
