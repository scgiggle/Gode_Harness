package com.gode.domain.agent.service.runtime.tool.intercept;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/** 参考 DSH timeout-policy：发出取消后仍等待工具结算，不 race、不重试。 */
public final class ToolTimeoutPolicy {
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "tool-deadline"); thread.setDaemon(true); return thread;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    private ToolTimeoutPolicy() {}

    public static CompletionStage<ToolExecutionResult> execute(long budgetMs, CancellationToken upstream,
            Function<CancellationToken, CompletionStage<ToolExecutionResult>> body) {
        if (budgetMs < 0) throw new IllegalArgumentException("timeoutMs must not be negative");
        if (budgetMs == 0) return body.apply(upstream);
        CancellationSource source = new CancellationSource();
        // 第一个取消原因获胜；完成后定时器不能再把成功改成超时。
        AtomicInteger state = new AtomicInteger(); // 0 active, 1 caller, 2 deadline, 3 settled
        CancellationToken.Registration link = upstream.onCancel(() -> {
            if (state.compareAndSet(0, 1)) source.cancel();
        });
        ScheduledFuture<?> timer = TIMER.schedule(() -> {
            if (state.compareAndSet(0, 2)) source.cancel();
        }, budgetMs, TimeUnit.MILLISECONDS);
        CompletionStage<ToolExecutionResult> stage;
        try { stage = Objects.requireNonNull(body.apply(source.token()), "Tool body returned null stage"); }
        catch (Throwable failure) { stage = CompletableFuture.failedFuture(failure); }
        return stage.handle((result, failure) -> {
            int reason = state.getAndSet(3);
            timer.cancel(false); link.close();
            if (failure != null) throw new CompletionException(failure);
            // 分布式写入结果未知比超时更重要，不能被定时器抹掉。
            if (reason != 2 || "TOOL_OUTCOME_UNKNOWN".equals(result.errorCode())) return result;
            var content = new ArrayList<ContentBlock>();
            content.add(new TextBlock("TOOL_TIMEOUT: 工具超过 " + budgetMs
                    + " ms，已请求取消并等待本次工作结算。已发送的写入不会回滚，勿自动重试。以下为结算结果："));
            content.addAll(result.content());
            return new ToolExecutionResult(content, true, "TOOL_TIMEOUT", result.additionalContexts(), false);
        });
    }
}
