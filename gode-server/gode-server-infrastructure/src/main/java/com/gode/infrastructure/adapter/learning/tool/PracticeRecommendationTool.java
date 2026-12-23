package com.gode.infrastructure.adapter.learning.tool;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.learning.recommend.service.PracticeRecommendationService;
import com.gode.domain.learning.recommend.adapter.port.IPracticeProgressPort;
import java.util.*;
import java.util.concurrent.*;

/** 提供事实候选和可信账号状态；本轮模型负责最终选择与解释，不额外调用推荐模型。 */
public final class PracticeRecommendationTool implements RuntimeTool {
    private static final String INSTRUCTIONS = "根据用户本轮要求、当前题难度、候选相似依据及通过状态，选择最适合的 1–3 道题，在聊天回复中给出简短推荐理由。"
            + "默认优先未通过、非会员且难度适合的题；用户要求复习或挑战时可调整。已尝试未通过不等于从未做过，未知不等于未通过，"
            + "进度来自本地同步快照，不声称已实时核查官网。只能选择 candidates 中的真实题目，不能编造题号、通过状态或官方相似关系。"
            + "每道题用返回的 url 写 Markdown 链接，例如 [15. 三数之和](https://leetcode.cn/problems/3sum/)，点击在工作台打开。"
            + "候选不足时少推荐，没有候选时如实说明；不要把整个候选列表发给用户。";
    private final PracticeRecommendationService service;
    private final IPracticeProgressPort progress;
    private final ObjectMapper json;
    private final ToolSchema schema;
    public PracticeRecommendationTool(PracticeRecommendationService service, IPracticeProgressPort progress, ObjectMapper json) {
        this.service = Objects.requireNonNull(service); this.progress = Objects.requireNonNull(progress); this.json = Objects.requireNonNull(json);
        var params = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        params.putObject("properties").putObject("problemSlug").put("type", "string").put("description", "当前题目真实的 slug，来自本轮题目上下文");
        params.putArray("required").add("problemSlug");
        schema = new ToolSchema("practice_recommend", "用户要求下一题、相似题或练习推荐时必须先调用。返回真实候选题、难度、官方相似或标签交集依据、"
                + "当前账号已同步的通过状态。结合用户要求选出 1–3 道，在聊天中说明理由，并用结果中的 url 生成题目 Markdown 链接。"
                + "未知状态不能当作未通过，不编造候选题或官方关系。只读。", params);
    }
    public ToolSchema schema() { return schema; }
    public boolean isAvailable(ToolExecutionContext context) { return true; }
    public boolean isConcurrencySafe(JsonNode args) { return true; }
    public long timeoutMs(JsonNode args) { return 20000; }
    public void validateArguments(JsonNode args) {
        LearningToolSupport.objectArguments(args, Set.of("problemSlug"));
        if (!args.path("problemSlug").isTextual() || !args.path("problemSlug").asText().matches("[a-zA-Z0-9-]{1,180}")) throw new IllegalArgumentException("题目标识错误");
    }
    public CompletionStage<ToolExecutionResult> execute(String callId, JsonNode args, ToolExecutionContext context, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        try {
            var candidates = service.candidates(args.path("problemSlug").asText());
            cancellation.throwIfCancelled();
            return progress.read(context.sessionId(), candidates.problems().stream().map(PracticeRecommendationService.Candidate::slug).toList(), cancellation)
                    .handle((snapshot, failure) -> {
                        cancellation.throwIfCancelled();
                        if (failure != null) return failed(failure);
                        var result = json.createObjectNode();
                        result.set("currentProblem", json.valueToTree(candidates.currentProblem()));
                        result.put("instructions", INSTRUCTIONS);
                        result.put("signedIn", snapshot.signedIn());
                        result.put("progressComplete", snapshot.complete());
                        result.put("progressUpdatedAt", snapshot.updatedAt());
                        if (candidates.warning() != null) result.put("warning", candidates.warning());
                        var rows = result.putArray("candidates");
                        for (var candidate : candidates.problems()) {
                            var row = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(candidate);
                            String status = snapshot.signedIn() ? snapshot.statuses().get(candidate.slug()) : null;
                            row.put("status", status != null ? status : snapshot.signedIn() && snapshot.complete() ? "not_started" : "unknown");
                            row.put("url", "https://leetcode.cn/problems/" + candidate.slug() + "/");
                            rows.add(row);
                        }
                        result.put("statusLegend", "ac=已通过；notac=已尝试未通过；not_started=完整快照中无提交状态；unknown=未登录或尚未同步，不能推断是否通过");
                        return LearningToolSupport.success(result.toString());
                    });
        } catch (CancellationException cancelled) { throw cancelled; }
        catch (Exception failure) { return CompletableFuture.completedFuture(failed(failure)); }
    }
    private static ToolExecutionResult failed(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException) && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof CancellationException cancelled) throw cancelled;
        return ToolExecutionResult.failure("RECOMMENDATION_FAILED", failure instanceof IllegalArgumentException
                ? failure.getMessage() : "读取推荐候选或当前账号进度失败，请稍后重试；不要编造通过状态。");
    }
}
