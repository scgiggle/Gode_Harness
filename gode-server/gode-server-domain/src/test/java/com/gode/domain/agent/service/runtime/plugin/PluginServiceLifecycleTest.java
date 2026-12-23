package com.gode.domain.agent.service.runtime.plugin;

import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class PluginServiceLifecycleTest {
    final ServiceKey<CharSequence> text = new ServiceKey<>("test.text", CharSequence.class);
    final ServiceKey<Runnable> action = new ServiceKey<>("test.action", Runnable.class);
    final HarnessServices services = new HarnessServices();
    final AgentRegistry agents = new AgentRegistry();
    final PluginManager manager = new PluginManager(new InMemoryToolRegistry(), new ToolExecutionListenerRegistry(),
            new ToolInterceptorRegistry(), new ModelContextRegistry(), agents, services);

    HarnessPlugin plugin(String id, Set<ServiceKey<?>> required, Consumer<PluginContext> setup) {
        return new HarnessPlugin() {
            public String id() { return id; }
            public Set<ServiceKey<?>> requiredServices() { return required; }
            public void apply(PluginContext context) { setup.accept(context); }
        };
    }

    @Test void stagesExportsUntilSetupSucceedsAndRemovesThemBeforeResourceCleanup() throws Exception {
        var cleaned = new AtomicBoolean();
        manager.start(plugin("provider", Set.of(), ctx -> {
            ctx.provide(text, "hello");
            assertThrows(IllegalStateException.class, () -> services.require(text));
            ctx.onDispose(() -> {
                assertThrows(IllegalStateException.class, () -> services.require(text));
                cleaned.set(true);
            });
        }));
        assertEquals("hello", services.require(text));
        manager.close();
        assertTrue(cleaned.get());
    }

    @Test void missingOrUndeclaredDependenciesFailBeforeTheyCanBeUsed() throws Exception {
        var entered = new AtomicBoolean();
        assertThrows(IllegalStateException.class, () -> manager.start(plugin("consumer", Set.of(text), ctx -> entered.set(true))));
        assertFalse(entered.get());
        manager.start(plugin("provider", Set.of(), ctx -> ctx.provide(text, "value")));
        assertThrows(IllegalStateException.class, () -> manager.start(plugin("hidden-dependency", Set.of(), ctx -> ctx.require(text))));
        manager.close();
    }

    @Test void serviceDependenciesProtectProviderLifetimeAndUseReverseShutdown() throws Exception {
        var cleaned = new ArrayList<String>();
        manager.start(plugin("provider", Set.of(), ctx -> {
            ctx.provide(text, "first"); ctx.onDispose(() -> cleaned.add("provider"));
        }));
        manager.start(plugin("consumer", Set.of(text), ctx -> {
            assertEquals("first", ctx.require(text)); ctx.onDispose(() -> cleaned.add("consumer"));
        }));
        assertThrows(IllegalStateException.class, () -> manager.stop("provider"));
        manager.close();
        assertEquals(List.of("consumer", "provider"), cleaned);
    }

    @Test void batchConflictPublishesNothingAndPreservesOriginalService() throws Exception {
        var cleaned = new AtomicBoolean();
        manager.start(plugin("original", Set.of(), ctx -> ctx.provide(text, "original")));
        assertThrows(IllegalStateException.class, () -> manager.start(plugin("duplicate", Set.of(), ctx -> {
            ctx.provide(action, () -> {});
            ctx.provide(text, "duplicate");
            ctx.onDispose(() -> cleaned.set(true));
        })));
        assertTrue(cleaned.get());
        assertEquals("original", services.require(text));
        assertThrows(IllegalStateException.class, () -> services.require(action));
        assertThrows(IllegalStateException.class, () -> services.require(new ServiceKey<>(text.name(), Runnable.class)));
        manager.close();
    }

    @Test void factoryPublicationFailureRollsBackAlreadyPublishedServices() throws Exception {
        manager.start(plugin("factory", Set.of(), ctx -> ctx.registerAgentFactory(ignored -> null)));
        assertThrows(IllegalStateException.class, () -> manager.start(plugin("conflict", Set.of(), ctx -> {
            ctx.provide(text, "not retained");
            ctx.registerAgentFactory(ignored -> null);
        })));
        assertThrows(IllegalStateException.class, () -> services.require(text));
        assertEquals(List.of("factory"), manager.installed());
        manager.close();
    }

    @Test void oldDisposerCannotRemoveReplacementWithSameOwnerAndValue() {
        String same = "same instance";
        Runnable old = services.publish("provider", Map.of(text, same));
        old.run();
        Runnable replacement = services.publish("provider", Map.of(text, same));
        old.run();
        assertSame(same, services.require(text));
        replacement.run();
        assertThrows(IllegalStateException.class, () -> services.require(text));
    }

    @Test void assemblyFailureOnlyRollsBackItsOwnPlugins() throws Exception {
        manager.start(plugin("base", Set.of(), ctx -> ctx.provide(text, "base")));
        try (var group = new PluginAssembly(manager)) {
            group.start(plugin("business", Set.of(text), ctx -> ctx.provide(action, () -> {})));
            assertThrows(IllegalArgumentException.class, () -> group.start(plugin("broken", Set.of(), ctx -> {
                throw new IllegalArgumentException("broken");
            })));
        }
        assertEquals("base", services.require(text));
        assertThrows(IllegalStateException.class, () -> services.require(action));
        assertEquals(List.of("base"), manager.installed());
        manager.close();
    }

    @Test void selectionRejectsUnknownAndDuplicateIds() {
        var provider = plugin("provider", Set.of(), ctx -> {});
        assertSame(provider, PluginSelection.select(List.of(provider), "provider"));
        assertThrows(IllegalArgumentException.class, () -> PluginSelection.select(List.of(provider), "absent"));
        assertThrows(IllegalArgumentException.class, () -> PluginSelection.select(List.of(provider, provider), "provider"));
    }
}
