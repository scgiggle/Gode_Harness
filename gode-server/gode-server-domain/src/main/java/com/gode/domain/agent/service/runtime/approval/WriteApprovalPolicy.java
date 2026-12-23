package com.gode.domain.agent.service.runtime.approval;

import com.gode.domain.agent.model.valobj.tool.intercept.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolExecutionInterceptor;
import java.util.*;
import java.util.concurrent.*;

/** 审批范围由部署代码决定，模型不能用参数关闭。清单更新和只读操作不审批。 */
public final class WriteApprovalPolicy implements ToolExecutionInterceptor {
    public CompletionStage<PreToolDecision> before(ToolInvocation invocation) {
        String action = invocation.arguments().path("action").asText();
        boolean write = switch (invocation.name()) {
            case "leetcode_notes" -> action.equals("save");
            case "mistake_book" -> Set.of("save", "mark_unmastered", "start_review", "mark_mastered", "delete").contains(action);
            case "workbench_plugin" -> Set.of("install", "enable", "disable", "remove").contains(action);
            case "write_skill" -> action.equals("save");
            default -> false;
        };
        return CompletableFuture.completedFuture(write
                ? PreToolDecision.ask("此操作将修改" + (invocation.name().equals("leetcode_notes") ? "力扣个人笔记" : invocation.name().equals("mistake_book") ? "本地错题本" : invocation.name().equals("write_skill") ? "本地 Skill 文件" : "工作台插件") + "，请确认本次工具参数后允许或拒绝。")
                : PreToolDecision.allow());
    }
}
