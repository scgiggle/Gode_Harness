package com.gode.domain.agent.service.runtime.scope;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import java.util.*;

/** Agent-local capabilities. Children inherit ancestors, never siblings; disposal revokes registrations.
 * This routes trusted in-process capabilities and is not an operating-system sandbox. */
public final class AgentCapabilityScope implements AutoCloseable {
    private final String id;
    private final AgentCapabilityScope parent;
    private final InMemoryToolRegistry tools;
    private final ModelContextRegistry prompts;
    private final ToolExecutionListenerRegistry listeners;
    private final ToolInterceptorRegistry interceptors;
    private final Set<AgentCapabilityScope> children = new LinkedHashSet<>();
    private final PluginCleanupScope cleanup = new PluginCleanupScope();
    private boolean closed;
    private final List<java.util.function.Consumer<CancellationToken>> turnStarts = new ArrayList<>();
    private final List<Runnable> turnEnds = new ArrayList<>();
    public synchronized void onTurn(java.util.function.Consumer<CancellationToken> start, Runnable end) {
        checkOpen(); turnStarts.add(Objects.requireNonNull(start)); turnEnds.add(Objects.requireNonNull(end));
    }
    public void beginTurn(CancellationToken cancellation) {
        List<java.util.function.Consumer<CancellationToken>> starts;
        synchronized (this) { checkOpen(); starts = List.copyOf(turnStarts); }
        starts.forEach(start -> start.accept(cancellation));
    }
    public void endTurn() {
        List<Runnable> ends;
        synchronized (this) { ends = new ArrayList<>(turnEnds); }
        Collections.reverse(ends);
        Throwable failure = null;
        for (var end : ends) try { end.run(); }
        catch (RuntimeException | Error ex) { if (failure == null) failure = ex; else failure.addSuppressed(ex); }
        if (failure instanceof RuntimeException ex) throw ex;
        if (failure instanceof Error ex) throw ex;
    }

    public AgentCapabilityScope(InMemoryToolRegistry tools, ModelContextRegistry prompts,
            ToolExecutionListenerRegistry listeners, ToolInterceptorRegistry interceptors) {
        this.id = "global"; this.parent = null;
        this.tools = Objects.requireNonNull(tools); this.prompts = Objects.requireNonNull(prompts);
        this.listeners = Objects.requireNonNull(listeners); this.interceptors = Objects.requireNonNull(interceptors);
    }

    private AgentCapabilityScope(String id, AgentCapabilityScope parent, Set<String> allowedTools) {
        if (Objects.requireNonNull(id).isBlank()) throw new IllegalArgumentException("Scope id is blank");
        this.id = id; this.parent = parent;
        tools = new InMemoryToolRegistry(parent.tools, allowedTools, this::isOpen);
        prompts = new ModelContextRegistry(parent.prompts, this::isOpen);
        listeners = new ToolExecutionListenerRegistry(parent.listeners, this::isOpen);
        interceptors = new ToolInterceptorRegistry(parent.interceptors, this::isOpen);
    }

    /** null means inherit all visible tools; an empty set deliberately grants no tools. */
    public synchronized AgentCapabilityScope child(String id, Set<String> allowedTools) {
        checkOpen();
        var child = new AgentCapabilityScope(id, this, allowedTools == null ? null : Set.copyOf(allowedTools));
        children.add(child);
        return child;
    }
    public String id() { return id; }
    public int depth() { return parent == null ? 0 : parent.depth() + 1; }
    public synchronized boolean isOpen() { return !closed && (parent == null || parent.isOpen()); }
    private void checkOpen() { if (!isOpen()) throw new IllegalStateException("Agent scope is closed: " + id); }
    public InMemoryToolRegistry tools() { checkOpen(); return tools; }
    public ModelContextRegistry prompts() { checkOpen(); return prompts; }
    public ToolInterceptorRegistry interceptors() { checkOpen(); return interceptors; }
    public PluginContext context() {
        checkOpen();
        var context = new PluginContext(tools, listeners, interceptors, prompts, new AgentRegistry());
        cleanup.onDispose(context::close);
        return context;
    }
    public void onDispose(Runnable action) { cleanup.onDispose(action); }

    /** Bind trusted identity at creation; model arguments cannot select another Agent's scope. */
    public IToolRuntimePort runtime(ObjectMapper json, IToolApprovalPort approvals,
            String agentId, String userId, String sessionId) {
        checkOpen();
        var delegate = new DefaultToolRuntime(tools, json, listeners, interceptors, approvals);
        return new IToolRuntimePort() {
            private void check(ToolExecutionContext context) {
                checkOpen();
                if (!agentId.equals(context.agentId()) || !userId.equals(context.userId()) || !sessionId.equals(context.sessionId()))
                    throw new IllegalArgumentException("Tool context does not own this Agent scope");
            }
            public java.util.List<com.gode.domain.agent.model.valobj.llm.ToolSchema> schemas(ToolExecutionContext c) {
                check(c); return delegate.schemas(c);
            }
            public java.util.concurrent.CompletionStage<com.gode.domain.agent.model.valobj.tool.ToolExecutionResult> execute(
                    com.gode.domain.agent.model.valobj.llm.ToolCallBlock call, ToolExecutionContext c, CancellationToken token) {
                check(c); return delegate.execute(call, c, token);
            }
            public ToolCallPlan plan(com.gode.domain.agent.model.valobj.llm.ToolCallBlock call, ToolExecutionContext c, CancellationToken token) {
                check(c); return delegate.plan(call, c, token);
            }
        };
    }

    @Override public void close() {
        List<AgentCapabilityScope> owned;
        synchronized (this) {
            if (closed) return;
            closed = true; owned = new ArrayList<>(children); children.clear();
        }
        Throwable failure = null;
        Collections.reverse(owned);
        try { cleanup.close(); }
        catch (RuntimeException | Error ex) { if (failure == null) failure = ex; else failure.addSuppressed(ex); }
        for (var child : owned) try { child.close(); }
        catch (RuntimeException | Error ex) { if (failure == null) failure = ex; else failure.addSuppressed(ex); }
        if (parent != null) synchronized (parent) { parent.children.remove(this); }
        if (failure instanceof RuntimeException ex) throw ex;
        if (failure instanceof Error ex) throw ex;
    }
}
