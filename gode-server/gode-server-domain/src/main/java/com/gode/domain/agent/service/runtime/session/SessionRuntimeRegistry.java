package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.session.SessionEvent;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** 工具通过可信 sessionId 找到当前轮次的日志与事件出口；不接收模型提供的会话归属。 */
public final class SessionRuntimeRegistry {
    public record Binding(SessionLog session, String requestId, Consumer<SessionEvent> events) {
        public Binding {
            Objects.requireNonNull(session); Objects.requireNonNull(requestId); Objects.requireNonNull(events);
        }
    }
    private final Map<String, Binding> bindings = new ConcurrentHashMap<>();

    public void bind(SessionLog session, String requestId, Consumer<SessionEvent> events) {
        if (bindings.putIfAbsent(session.sessionId(), new Binding(session, requestId, events)) != null)
            throw new IllegalStateException("会话已有运行中的请求");
    }
    public Binding require(String sessionId) {
        Binding binding = bindings.get(sessionId);
        if (binding == null) throw new IllegalStateException("会话当前没有活跃轮次");
        return binding;
    }
    public void unbind(String sessionId, String requestId) {
        bindings.computeIfPresent(sessionId, (id, binding) -> binding.requestId().equals(requestId) ? null : binding);
    }
}
