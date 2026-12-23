package com.gode.domain.agent.service.runtime.telemetry;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.model.valobj.llm.TokenUsage;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** 观察失败不得改变对话、持久化或取消的结果。SDK/导出器的普通异常在此隔离。 */
public final class SafeRuntimeTelemetry implements IRuntimeTelemetry {
    private final IRuntimeTelemetry delegate;
    public SafeRuntimeTelemetry(IRuntimeTelemetry delegate) { this.delegate = Objects.requireNonNull(delegate); }
    public static IRuntimeTelemetry wrap(IRuntimeTelemetry telemetry) {
        return telemetry instanceof SafeRuntimeTelemetry || telemetry == NOOP ? telemetry : new SafeRuntimeTelemetry(telemetry);
    }
    public static Operation child(Operation parent, Kind kind, Map<String, Object> attributes) {
        try { return new SafeOperation(Objects.requireNonNull(parent.child(kind, attributes))); }
        catch (RuntimeException ignored) { return NONE; }
    }
    public Operation start(Kind kind, Operation parent, Map<String, Object> attributes) {
        return start(kind, parent, attributes, List.of());
    }
    public Operation start(Kind kind, Operation parent, Map<String, Object> attributes, List<TraceReference> links) {
        try {
            Operation actualParent = parent instanceof SafeOperation safe ? safe.delegate : parent;
            return new SafeOperation(Objects.requireNonNull(delegate.start(kind, actualParent, attributes, links)));
        } catch (RuntimeException ignored) { return NONE; }
    }
    private static final class SafeOperation implements Operation {
        final Operation delegate;
        final AtomicBoolean ended = new AtomicBoolean();
        SafeOperation(Operation delegate) { this.delegate = delegate; }
        public void modelRequest(com.gode.domain.agent.model.valobj.llm.GenerateOptions request) {
            try { delegate.modelRequest(request); } catch (RuntimeException ignored) {}
        }
        public void modelWireRequest(com.fasterxml.jackson.databind.JsonNode body) {
            try { delegate.modelWireRequest(body); } catch (RuntimeException ignored) {}
        }
        public void modelChunk(com.gode.domain.agent.model.valobj.llm.StreamChunk chunk) {
            try { delegate.modelChunk(chunk); } catch (RuntimeException ignored) {}
        }
        public void modelResult(com.gode.domain.agent.model.valobj.llm.LlmCallResult result) {
            try { delegate.modelResult(result); } catch (RuntimeException ignored) {}
        }
        public Operation child(Kind kind, Map<String, Object> attributes) {
            if (ended.get()) return NONE;
            return SafeRuntimeTelemetry.child(delegate, kind, attributes);
        }
        public String traceId() {
            try { return delegate.traceId(); } catch (RuntimeException ignored) { return ""; }
        }
        public TraceReference reference() {
            try { return delegate.reference(); } catch (RuntimeException ignored) { return null; }
        }
        public void attribute(String name, Object value) {
            try { delegate.attribute(name, value); } catch (RuntimeException ignored) {}
        }
        public void firstOutput() { try { delegate.firstOutput(); } catch (RuntimeException ignored) {} }
        public void firstText() { try { delegate.firstText(); } catch (RuntimeException ignored) {} }
        public void usage(TokenUsage usage) { try { delegate.usage(usage); } catch (RuntimeException ignored) {} }
        public void finish(String outcome, String errorType) {
            if (ended.compareAndSet(false, true)) {
                try { delegate.finish(outcome, errorType); } catch (RuntimeException ignored) {}
            }
        }
    }
}
