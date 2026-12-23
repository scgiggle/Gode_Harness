package com.gode.domain.agent.service.runtime.scope;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.tool.*;
import com.gode.domain.agent.model.valobj.tool.intercept.PreToolDecision;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.builtin.EchoTool;
import com.gode.domain.agent.service.runtime.tool.intercept.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class AgentCapabilityScopeTest {
    final ObjectMapper json = new ObjectMapper();
    final ToolExecutionContext identity = new ToolExecutionContext("agent", "user", "session", 1, 1);
    AgentCapabilityScope root() { return new AgentCapabilityScope(new InMemoryToolRegistry(), new ModelContextRegistry(),
            new ToolExecutionListenerRegistry(), new ToolInterceptorRegistry()); }

    @Test void nearestDefinitionWinsWithoutLeakingToParentsOrSiblingsAndDisposalRevokesPlans() {
        try (var root = root(); var a = root.child("a", null); var b = root.child("b", null)) {
            var global = new EchoTool(json); var local = new EchoTool(json);
            root.context().register(global); a.context().register(local);
            assertSame(local, a.tools().lookup("echo").orElseThrow());
            assertSame(global, root.tools().lookup("echo").orElseThrow());
            assertSame(global, b.tools().lookup("echo").orElseThrow());
            var runtime = a.runtime(json, IToolApprovalPort.UNAVAILABLE, "agent", "user", "session");
            var planned = runtime.plan(new ToolCallBlock("call", "echo", "{\"text\":\"hello\"}"), identity, new CancellationSource().token());
            a.close();
            assertEquals("TOOL_NOT_ALLOWED", planned.prepare().toCompletableFuture().join().execute().toCompletableFuture().join().errorCode());
            assertThrows(IllegalStateException.class, () -> runtime.schemas(identity));
            assertSame(global, b.tools().lookup("echo").orElseThrow());
        }
    }
    @Test void toolAllowListsCannotBeWidenedByNestedScopesOrGuessedCalls() {
        try (var root = root(); var child = root.child("child", Set.of()); var nested = child.child("nested", Set.of("echo"))) {
            root.context().register(new EchoTool(json));
            assertTrue(nested.tools().all().isEmpty());
            assertThrows(IllegalStateException.class, () -> nested.context().register(new EchoTool(json)));
            var runtime = child.runtime(json, IToolApprovalPort.UNAVAILABLE, "agent", "user", "session");
            assertEquals("UNKNOWN_TOOL", runtime.execute(new ToolCallBlock("call", "echo", "{}"), identity,
                    new CancellationSource().token()).toCompletableFuture().join().errorCode());
            assertThrows(IllegalArgumentException.class, () -> runtime.schemas(new ToolExecutionContext("other", "user", "session", 1, 1)));
        }
    }
    @Test void promptSectionsShadowByNameAndAnonymousContributionsAccumulate() {
        try (var root = root(); var child = root.child("child", null); var sibling = root.child("sibling", null)) {
            var calls = new ArrayList<String>();
            root.context().beforeModel("role", (s, c, t) -> calls.add("global"));
            child.context().beforeModel("role", (s, c, t) -> calls.add("child"));
            child.context().beforeModel((s, c, t) -> calls.add("extra"));
            child.prompts().contribute(new SessionLog("session"), identity, new CancellationSource().token());
            assertEquals(List.of("child", "extra"), calls); calls.clear();
            sibling.prompts().contribute(new SessionLog("session"), identity, new CancellationSource().token());
            assertEquals(List.of("global"), calls);
        }
    }
    @Test void ancestorPoliciesStillApplyAndLocalPoliciesDoNotAffectSiblings() {
        try (var root = root(); var a = root.child("a", null); var b = root.child("b", null)) {
            root.context().register(new EchoTool(json));
            a.context().interceptTools(new ToolExecutionInterceptor() {
                public java.util.concurrent.CompletionStage<PreToolDecision> before(com.gode.domain.agent.model.valobj.tool.intercept.ToolInvocation invocation) {
                    return CompletableFuture.completedFuture(PreToolDecision.deny("local policy"));
                }
            });
            var call = new ToolCallBlock("call", "echo", "{\"text\":\"hello\"}");
            assertTrue(a.runtime(json, IToolApprovalPort.UNAVAILABLE, "agent", "user", "session")
                    .execute(call, identity, new CancellationSource().token()).toCompletableFuture().join().isError());
            assertFalse(b.runtime(json, IToolApprovalPort.UNAVAILABLE, "agent", "user", "session")
                    .execute(call, identity, new CancellationSource().token()).toCompletableFuture().join().isError());
        }
    }
}
