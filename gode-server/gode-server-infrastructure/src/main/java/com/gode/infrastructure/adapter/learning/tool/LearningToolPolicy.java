package com.gode.infrastructure.adapter.learning.tool;

import com.gode.domain.agent.model.valobj.tool.intercept.PreToolDecision;
import com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolExecutionInterceptor;
import com.gode.domain.learning.adapter.port.ILearningAccountPort;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 学习业务的执行策略，通过插件挂接，不向通用运行层加入力扣分支。 */
public final class LearningToolPolicy implements ToolExecutionInterceptor {
    private final ILearningAccountPort accounts;
    private final boolean readOnly;

    public LearningToolPolicy(ILearningAccountPort accounts, boolean readOnly) {
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.readOnly = readOnly;
    }

    @Override public CompletionStage<PreToolDecision> before(ToolInvocation invocation) {
        String action = invocation.arguments().path("action").asText();
        boolean notes = invocation.name().equals("leetcode_notes");
        boolean mistakes = invocation.name().equals("mistake_book");
        boolean write = (notes && action.equals("save"))
                || (mistakes && Set.of("save", "mark_unmastered", "start_review", "mark_mastered", "delete").contains(action));
        if (readOnly && write) return decision(PreToolDecision.deny(
                "当前 Agent 学习工具处于只读模式，未执行保存、状态修改或删除。可以继续查询和分析。"));
        if (notes && !action.equals("describe")) {
            try {
                if (!accounts.owner(invocation.context().sessionId()).startsWith("leetcode:"))
                    return decision(PreToolDecision.deny("请先在桌面登录力扣账号，再读取或保存个人笔记。"));
            } catch (IllegalArgumentException unbound) {
                return decision(PreToolDecision.deny("当前调用未绑定桌面账号，请从桌面对话发起操作。"));
            }
        }
        return decision(PreToolDecision.allow());
    }

    private static CompletionStage<PreToolDecision> decision(PreToolDecision decision) {
        return CompletableFuture.completedFuture(decision);
    }
}
