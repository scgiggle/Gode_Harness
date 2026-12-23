package com.gode.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.builtin.BasicCompactionPlugin;
import com.gode.domain.agent.service.runtime.plugin.capability.*;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.gode.infrastructure.adapter.llm.plugin.ChatCompletionsModelPlugin;
import com.gode.infrastructure.adapter.session.plugin.JsonlSessionStoragePlugin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import java.util.List;
import java.util.Set;
import com.gode.domain.agent.service.runtime.plugin.load.*;
import com.gode.desktop.plugin.HarnessPluginSettings;

/** 先启动基础能力，再由桌面装配业务工具与 Loop；所有插件仍属于同一管理器。 */
@Configuration(proxyBeanMethods = false)
public class HarnessRuntimeConfiguration {
    @Bean PluginLoadPlan harnessPluginPlan(ObjectMapper json,
            @Value("${gode.harness.plugins.file:}") String path) throws java.io.IOException {
        return HarnessPluginSettings.read(json, path);
    }
    @Bean PluginCatalog harnessPluginCatalog() {
        var catalog = new PluginCatalog();
        java.util.ServiceLoader.load(HarnessPluginModule.class).forEach(module -> module.register(catalog));
        return catalog;
    }
    @Bean com.gode.infrastructure.adapter.telemetry.OpenTelemetryPlugin openTelemetryPlugin() {
        return new com.gode.infrastructure.adapter.telemetry.OpenTelemetryPlugin(
                com.gode.infrastructure.adapter.telemetry.OtelSettings.fromEnvironment(System.getenv()),
                com.gode.infrastructure.adapter.telemetry.modelcall.ModelCallRecordSettings.fromEnvironment(System.getenv(),
                        WorkbenchPaths.dataDirectory(System.getenv(), "GODE_MODEL_RECORDING_ROOT", "model-calls")));
    }
    @Bean HarnessServices harnessServices() { return new HarnessServices(); }
    @Bean ModelProviderPlugin chatCompletionsModelPlugin(ObjectMapper json,
            @Value("${gode.model.io.threads:2}") int threads) { return new ChatCompletionsModelPlugin(json, threads); }
    @Bean SessionStoragePlugin jsonlSessionStoragePlugin() {
        return new JsonlSessionStoragePlugin(WorkbenchPaths.dataDirectory(System.getenv(), "GODE_SESSION_ROOT", "sessions"));
    }
    @Bean CompactionProviderPlugin basicCompactionPlugin(ObjectMapper json) { return new BasicCompactionPlugin(json); }

    @Bean(destroyMethod = "close") PluginManager harnessPlugins(InMemoryToolRegistry tools,
            ToolExecutionListenerRegistry listeners, ToolInterceptorRegistry interceptors,
            ModelContextRegistry contexts, AgentRegistry agents, HarnessServices services,
            List<ModelProviderPlugin> models, List<SessionStoragePlugin> stores, List<CompactionProviderPlugin> compactions,
            @Value("${gode.model.adapter:chat-completions}") String modelId,
            @Value("${gode.session.storage:session-jsonl}") String storageId,
            @Value("${gode.context.compaction:compaction-basic}") String compactionId,
            com.gode.infrastructure.adapter.telemetry.OpenTelemetryPlugin telemetry, PluginLoadPlan plan, PluginCatalog catalog) throws Exception {
        var manager = new PluginManager(tools, listeners, interceptors, contexts, agents, services);
        try {
            catalog.register(new PluginCatalog.Definition(telemetry.id(), Set.of(RuntimeServices.TELEMETRY), config -> {
                HarnessPluginSettings.noConfig(config); return telemetry;
            }));
            for (var plugin : models) catalog.register(new PluginCatalog.Definition(plugin.id(), Set.of(RuntimeServices.MODEL), config -> {
                HarnessPluginSettings.noConfig(config); return plugin;
            }));
            for (var plugin : stores) catalog.register(new PluginCatalog.Definition(plugin.id(), Set.of(RuntimeServices.SESSIONS, RuntimeServices.CHILD_SESSIONS), config -> {
                HarnessPluginSettings.noConfig(config); return plugin;
            }));
            for (var plugin : compactions) catalog.register(new PluginCatalog.Definition(plugin.id(), Set.of(RuntimeServices.COMPACTION), config -> {
                HarnessPluginSettings.noConfig(config); return plugin;
            }));
            var roots = List.of(telemetry.id(), modelId, storageId, compactionId);
            new ConfiguredPluginLoader(manager, services, catalog, plan).load(roots, Set.copyOf(roots), Set.of());
            // 提供方必须确实发布约定能力，不能等到第一轮对话才发现缺失。
            services.require(RuntimeServices.MODEL);
            services.require(RuntimeServices.SESSIONS);
            services.require(RuntimeServices.COMPACTION);
            services.require(RuntimeServices.TELEMETRY);
            return manager;
        } catch (Exception | Error failure) {
            try { manager.close(); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** Spring 只暴露借用引用，资源由插件管理器关闭，避免重复销毁。 */
    @Bean(destroyMethod = "") ILlmRuntimeFactory modelRuntimeFactory(PluginManager owner, HarnessServices services) {
        return services.require(RuntimeServices.MODEL);
    }
    @Bean(destroyMethod = "") ISessionRepository sessionRepository(PluginManager owner, HarnessServices services) {
        return services.require(RuntimeServices.SESSIONS);
    }
}
