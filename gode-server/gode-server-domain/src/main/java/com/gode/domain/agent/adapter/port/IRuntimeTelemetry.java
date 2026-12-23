package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.llm.TokenUsage;
import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.LlmCallResult;
import com.gode.domain.agent.model.valobj.llm.StreamChunk;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.List;

/** 运行观察端口。显式传递父操作，避免异步线程及不同会话之间串联。 */
public interface IRuntimeTelemetry {
    enum Kind {
        TURN("agent.turn"), STEP("agent.step"), CONTEXT("context.prepare"),
        MODEL("model.request"), COMPACTION("context.compaction"),
        TOOL("tool.invoke"), TOOL_BODY("tool.dispatch"), USER_WAIT("user.wait"),
        TOOL_CLASSIFY("tool.classify"), TOOL_PREPARE("tool.prepare"), TOOL_VALIDATE("tool.validate"),
        TOOL_INTERCEPTOR("tool.interceptor"), TOOL_LISTENER("tool.listener"),
        TOOL_QUEUE("tool.queue"), TOOL_COMPLETE("tool.complete");
        private final String spanName;
        Kind(String spanName) { this.spanName = spanName; }
        public String spanName() { return spanName; }
    }

    Operation start(Kind kind, Operation parent, Map<String, Object> attributes);

    /** 独立执行仍保留因果关联；Link 不延长父操作，也不继承线程局部状态。 */
    default Operation start(Kind kind, Operation parent, Map<String, Object> attributes, List<TraceReference> links) {
        return start(kind, parent, attributes);
    }

    record TraceReference(String traceId, String spanId, boolean sampled) {
        public TraceReference {
            if (traceId == null || !traceId.matches("[0-9a-f]{32}") || traceId.equals("0".repeat(32))
                    || spanId == null || !spanId.matches("[0-9a-f]{16}") || spanId.equals("0".repeat(16)))
                throw new IllegalArgumentException("Invalid trace reference");
        }
    }

    interface Operation {
        /** 可选的本地调试记录；正文不得作为 Span 属性或指标标签上传。 */
        default void modelRequest(GenerateOptions request) {}
        /** 适配器完成编码后的正文，不包含 HTTP 地址或认证头；观察者不得修改参数。 */
        default void modelWireRequest(JsonNode body) {}
        /** 只在内存中保留有界增量，异常终止时也可记录部分输出。 */
        default void modelChunk(StreamChunk chunk) {}
        default void modelResult(LlmCallResult result) {}
        /** 显式从当前操作创建子阶段；不依赖工作线程的 ThreadLocal。旧实现默认不采集。 */
        default Operation child(Kind kind, Map<String, Object> attributes) { return NONE; }
        default String traceId() { return ""; }
        default TraceReference reference() { return null; }
        void attribute(String name, Object value);
        /** 首个非空文本、思考或工具参数增量；不是首个网络字节。 */
        void firstOutput();
        /** 首个非空回答文字；与思考或工具参数的 firstOutput 分开计量。 */
        default void firstText() {}
        /** 用量是累计快照，后一次替换前一次；未知时不填零。 */
        void usage(TokenUsage usage);
        /** 只传分类码，不传异常正文、消息或工具参数。重复结束无副作用。 */
        void finish(String outcome, String errorType);
    }

    Operation NONE = new Operation() {
        public void attribute(String name, Object value) {}
        public void firstOutput() {}
        public void usage(TokenUsage usage) {}
        public void finish(String outcome, String errorType) {}
    };
    IRuntimeTelemetry NOOP = (kind, parent, attributes) -> NONE;
}
