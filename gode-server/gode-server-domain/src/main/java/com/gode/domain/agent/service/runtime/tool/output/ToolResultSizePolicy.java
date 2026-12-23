package com.gode.domain.agent.service.runtime.tool.output;

import com.gode.domain.agent.adapter.port.IToolOutputStore;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation;
import com.gode.domain.agent.service.runtime.context.HeuristicTokenEstimator;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolExecutionInterceptor;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;

/** 参考 DSH spill-policy：后置策略之后先保存全文，再保留头尾与恢复地址。 */
public final class ToolResultSizePolicy implements ToolExecutionInterceptor {
    private final IToolOutputStore store;
    private final HeuristicTokenEstimator estimator;
    private final int maxInlineTokens;
    public ToolResultSizePolicy(IToolOutputStore store, HeuristicTokenEstimator estimator, int maxInlineTokens) {
        if (maxInlineTokens != 0 && (maxInlineTokens < 512 || maxInlineTokens > 65536))
            throw new IllegalArgumentException("工具结果预算必须为 0 或 512..65536");
        this.store = Objects.requireNonNull(store); this.estimator = Objects.requireNonNull(estimator);
        this.maxInlineTokens = maxInlineTokens;
    }

    @Override public CompletionStage<List<ContentBlock>> retain(ToolInvocation invocation, ToolExecutionResult result) {
        if (maxInlineTokens == 0 || invocation.name().equals(ReadToolResultTool.NAME)
                || result.content().stream().anyMatch(block -> !(block instanceof TextBlock))
                || estimator.estimateContent(result.content()) <= maxInlineTokens)
            return CompletableFuture.completedFuture(result.content());
        // 相邻文本按原顺序拼接；不改写为 JSON，不冒充完整的结构化结果。
        String text = result.content().stream().map(block -> ((TextBlock) block).text()).collect(java.util.stream.Collectors.joining());
        String errorPrefix = result.isError() ? result.errorCode() + ": " : "";
        String gap = "\n\n[... 中间内容已省略，当前仅为头尾预览 ...]\n\n";
        IToolOutputStore.Reference ref = store.saveText(invocation.context().sessionId(), invocation.name(), invocation.call().id(), text);
        // 以全部字节数预留提示长度；实际省略量不会比它更长。
        String worstNotice = notice(ref, ref.bytes());
        int maxUnits = Math.multiplyExact(maxInlineTokens - 4, 4); // 与现有启发式估算器一致
        int available = maxUnits - errorPrefix.length() - gap.length() - worstNotice.length();
        if (available < 0) throw new IllegalStateException("工具结果恢复提示超过预算");
        String head = head(text, (available + 1) / 2);
        String tail = tail(text, Math.min(available / 2, text.length() - head.length()));
        long omitted = ref.bytes() - utf8Bytes(head) - utf8Bytes(tail);
        List<ContentBlock> content = List.of(new TextBlock(errorPrefix + head + (omitted > 0 ? gap : "") + tail + notice(ref, omitted)));
        if (estimator.estimateContent(content) > maxInlineTokens)
            throw new IllegalStateException("工具结果预览超过预算");
        return CompletableFuture.completedFuture(content);
    }
    private static String notice(IToolOutputStore.Reference ref, long omittedBytes) {
        return "\n\n[工具结果已缩略；省略 " + omittedBytes + " UTF-8 字节。完整正文已保存：tool-output:"
                + ref.outputId() + "；总计 " + ref.characters() + " 个 Unicode 码点。需要原文时调用 read_tool_result，"
                + "outputId=\"" + ref.outputId() + "\"，offset=0；按 nextOffset 分页读取。"
                + "预览可能不是有效 JSON，不能当作完整数据，也不要为了取全文重复执行原工具。]";
    }
    private static long utf8Bytes(String text) { return text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length; }
    private static String head(String text, int units) {
        int end = Math.min(text.length(), units);
        if (end > 0 && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1)) && Character.isLowSurrogate(text.charAt(end))) end--;
        return text.substring(0, end);
    }
    private static String tail(String text, int units) {
        int start = Math.max(0, text.length() - units);
        if (start > 0 && start < text.length() && Character.isHighSurrogate(text.charAt(start - 1)) && Character.isLowSurrogate(text.charAt(start))) start++;
        return text.substring(start);
    }
}
