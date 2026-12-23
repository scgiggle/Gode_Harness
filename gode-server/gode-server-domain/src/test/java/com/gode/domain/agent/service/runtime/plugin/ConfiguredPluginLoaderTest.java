package com.gode.domain.agent.service.runtime.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.plugin.load.*;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.tool.InMemoryToolRegistry;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ConfiguredPluginLoaderTest {
    final ObjectMapper json = new ObjectMapper();
    HarnessPlugin plugin(String id, Set<String> deps, java.util.function.Consumer<PluginContext> apply) {
        return new HarnessPlugin() {
            public String id() { return id; }
            public Set<String> dependencies() { return deps; }
            public void apply(PluginContext context) { apply.accept(context); }
        };
    }
    @Test void automaticallyLoadsDependenciesAndRollsBackOnlyThisBatch() throws Exception {
        var catalog = new PluginCatalog(); var services = new HarnessServices();
        var order = new ArrayList<String>();
        catalog.register(new PluginCatalog.Definition("provider", Set.of(), config -> plugin("provider", Set.of(), ctx -> {
            order.add("start-provider"); ctx.onDispose(() -> order.add("stop-provider"));
        })));
        catalog.register(new PluginCatalog.Definition("consumer", Set.of(), config -> plugin("consumer", Set.of("provider"), ctx -> {
            ctx.onDispose(() -> order.add("stop-consumer")); throw new IllegalStateException("failure");
        })));
        try (var manager = new PluginManager(new InMemoryToolRegistry())) {
            manager.start(plugin("existing", Set.of(), ctx -> {}));
            assertThrows(IllegalStateException.class, () -> new ConfiguredPluginLoader(manager, services, catalog, PluginLoadPlan.empty())
                    .load(List.of("consumer"), Set.of(), Set.of()));
            assertEquals(List.of("existing"), manager.installed());
            assertEquals(List.of("start-provider", "stop-consumer", "stop-provider"), order);
        }
    }
    @Test void detectsCyclesDisabledDependenciesAndUnknownEntriesBeforeSetup() throws Exception {
        var catalog = new PluginCatalog(); var setup = new AtomicInteger();
        catalog.register(new PluginCatalog.Definition("a", Set.of(), config -> plugin("a", Set.of("b"), ctx -> setup.incrementAndGet())));
        catalog.register(new PluginCatalog.Definition("b", Set.of(), config -> plugin("b", Set.of("a"), ctx -> setup.incrementAndGet())));
        try (var manager = new PluginManager(new InMemoryToolRegistry())) {
            var loader = new ConfiguredPluginLoader(manager, new HarnessServices(), catalog, PluginLoadPlan.empty());
            assertTrue(assertThrows(IllegalArgumentException.class, () -> loader.load(List.of("a"), Set.of(), Set.of())).getMessage().contains("cycle"));
            var plan = PluginLoadPlan.parse(json.readTree("{\"plugins\":[{\"id\":\"b\",\"enabled\":false}]}"));
            assertThrows(IllegalArgumentException.class, () -> new ConfiguredPluginLoader(manager, new HarnessServices(), catalog, plan).load(List.of("a"), Set.of(), Set.of()));
            assertThrows(IllegalArgumentException.class, () -> PluginLoadPlan.parse(json.readTree("{\"plugins\":[{\"id\":\"missing\"}]}" )).validate(catalog));
            assertEquals(0, setup.get()); assertTrue(manager.installed().isEmpty());
        }
    }
    @Test void disabledOptionalPluginNeverConstructsItsImplementation() throws Exception {
        var catalog = new PluginCatalog(); var calls = new AtomicInteger();
        catalog.register(new PluginCatalog.Definition("optional", Set.of(), config -> { calls.incrementAndGet(); throw new AssertionError(); }));
        var plan = PluginLoadPlan.parse(json.readTree("{\"plugins\":[{\"id\":\"optional\",\"enabled\":false}]}"));
        try (var manager = new PluginManager(new InMemoryToolRegistry()); var group = new ConfiguredPluginLoader(manager, new HarnessServices(), catalog, plan)
                .load(List.of("optional"), Set.of(), Set.of())) { assertEquals(0, calls.get()); }
    }
    @Test void resolvesTypedServiceProviderBeforeConsumerAndStopsInDependencyOrder() throws Exception {
        var key = new ServiceKey<>("example", String.class); var catalog = new PluginCatalog(); var services = new HarnessServices();
        var tools = new InMemoryToolRegistry();
        catalog.register(new PluginCatalog.Definition("provider", Set.of(key), config -> plugin("provider", Set.of(), ctx -> ctx.provide(key, "value"))));
        catalog.register(new PluginCatalog.Definition("consumer", Set.of(), config -> new HarnessPlugin() {
            public String id() { return "consumer"; }
            public Set<ServiceKey<?>> requiredServices() { return Set.of(key); }
            public void apply(PluginContext context) { assertEquals("value", context.require(key)); }
        }));
        try (var manager = new PluginManager(tools, new com.gode.domain.agent.service.runtime.tool.ToolExecutionListenerRegistry(),
                new com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry(),
                new com.gode.domain.agent.service.runtime.context.ModelContextRegistry(), new com.gode.domain.agent.service.runtime.agent.AgentRegistry(), services);
             var assembly = new ConfiguredPluginLoader(manager, services, catalog, PluginLoadPlan.empty()).load(List.of("consumer"), Set.of(), Set.of())) {
            assertEquals(List.of("provider", "consumer"), manager.installed());
            assertThrows(IllegalStateException.class, () -> manager.stop("provider"));
        }
        assertThrows(IllegalStateException.class, () -> services.require(key));
    }
}
