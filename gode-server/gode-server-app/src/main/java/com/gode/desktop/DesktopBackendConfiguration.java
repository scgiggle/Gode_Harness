package com.gode.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.catalog.CatalogServer;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.agent.AgentLoopPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.ReactLoopPlugin;
import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.adapter.port.IToolRuntimePort;
import com.gode.domain.agent.adapter.port.IToolOutputStore;
import com.gode.domain.agent.adapter.port.ISessionHistoryQuery;
import com.gode.domain.agent.service.runtime.plugin.builtin.SessionHistoryPlugin;
import com.gode.infrastructure.adapter.session.query.SqliteSessionHistoryQuery;
import com.gode.infrastructure.adapter.workbench.editor.DesktopEditorBridge;
import com.gode.domain.agent.service.runtime.plugin.builtin.EditorToolsPlugin;
import com.gode.domain.agent.service.runtime.plugin.PluginManager;
import com.gode.domain.agent.service.runtime.plugin.builtin.EchoToolPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.ToolExecutionLogPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.ToolResultSizePlugin;
import com.gode.infrastructure.adapter.tool.output.FileToolOutputStore;
import com.gode.domain.agent.service.runtime.tool.InMemoryToolRegistry;
import com.gode.domain.agent.service.runtime.tool.ToolExecutionListenerRegistry;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.gode.domain.agent.adapter.port.ISessionRepository;
import com.gode.domain.agent.adapter.port.ILlmRuntimeFactory;
import com.gode.domain.agent.service.runtime.plugin.PluginAssembly;
import com.gode.domain.agent.service.runtime.plugin.PluginSelection;
import com.gode.domain.workbench.plugin.service.WorkbenchPluginService;
import com.gode.domain.workbench.plugin.adapter.repository.IWorkbenchPluginRepository;
import com.gode.infrastructure.adapter.workbench.plugin.FileWorkbenchPluginRepository;
import com.gode.infrastructure.adapter.workbench.plugin.tool.WorkbenchPluginTool;
import com.gode.trigger.http.WorkbenchPluginController;
import com.gode.trigger.http.MistakeBookController;
import com.gode.trigger.http.SkillLibraryController;
import com.gode.domain.learning.mistake.service.MistakeBookService;
import com.gode.infrastructure.adapter.learning.mistake.H2MistakeBookRepository;
import com.gode.infrastructure.adapter.learning.desktop.DesktopLearningBridge;
import com.gode.infrastructure.adapter.learning.tool.LearningToolsPlugin;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import com.gode.domain.agent.service.runtime.task.SessionTaskService;
import com.gode.domain.agent.service.runtime.approval.ToolApprovalService;
import com.gode.domain.agent.service.runtime.plugin.builtin.TaskAndApprovalPlugin;
import com.gode.domain.agent.service.runtime.plugin.builtin.SkillPlugin;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.skill.SkillRegistry;
import com.gode.infrastructure.adapter.skill.FileSkillProvider;
import com.gode.infrastructure.adapter.skill.ClasspathSkillProvider;
import com.gode.infrastructure.adapter.skill.FileSkillFileStore;
import java.util.List;
import java.util.Set;
import com.gode.domain.agent.service.runtime.plugin.load.*;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.scope.*;
import com.gode.domain.agent.service.runtime.plugin.builtin.SubagentsPlugin;
import com.gode.desktop.plugin.HarnessPluginSettings;

/** Spring 统一管理服务、插件、日志及线程池的启动和释放。 */
@Configuration(proxyBeanMethods = false)
public class DesktopBackendConfiguration {
    @Bean com.gode.domain.learning.memory.service.LearningMemoryService learningMemoryService() throws Exception {
        return new com.gode.domain.learning.memory.service.LearningMemoryService(
                new com.gode.infrastructure.adapter.learning.memory.H2LearningMemoryRepository(
                        WorkbenchPaths.dataDirectory(System.getenv(), "GODE_LEARNING_DATA_DIR", "learning")));
    }
    @Bean com.gode.domain.learning.coach.adapter.port.ILearningTextModel learningTextModel(com.gode.desktop.model.ModelConfigurationService models) {
        return new com.gode.infrastructure.adapter.learning.coach.LoopLearningTextModel(
                () -> models.current().runtime(), () -> models.current().settings().loop());
    }
    @Bean com.gode.domain.learning.recommend.service.PracticeRecommendationService practiceRecommendationService(CatalogServer catalog, ObjectMapper json) {
        return new com.gode.domain.learning.recommend.service.PracticeRecommendationService(catalog::problems,
                new com.gode.infrastructure.adapter.learning.recommend.LeetcodeSimilarProblemSource(json));
    }
    @Bean com.gode.domain.learning.coach.service.FollowUpSuggestionService followUpSuggestionService(
            com.gode.domain.learning.coach.adapter.port.ILearningTextModel model, ObjectMapper json) {
        return new com.gode.domain.learning.coach.service.FollowUpSuggestionService(model, json);
    }
    @Bean com.gode.trigger.http.LearningCoachController learningCoachController(
            com.gode.domain.learning.coach.adapter.port.ILearningTextModel model,
            com.gode.domain.learning.recommend.service.PracticeRecommendationService recommendations,
            com.gode.domain.learning.memory.service.LearningMemoryService memories, ObjectMapper json) {
        return new com.gode.trigger.http.LearningCoachController(
                new com.gode.domain.learning.coach.service.SubmissionReviewService(model, json), recommendations, memories, json);
    }
    @Bean com.gode.desktop.model.ModelConfigurationService modelConfigurationService(ObjectMapper json,
            ILlmRuntimeFactory factory) throws Exception {
        var file = WorkbenchPaths.dataRoot(System.getenv()).resolve("config/model.json");
        return new com.gode.desktop.model.ModelConfigurationService(System.getenv(),
                new com.gode.infrastructure.adapter.llm.config.FileModelConfigurationStore(file, json), factory);
    }
    @Bean LoopChatSettings loopChatSettings(com.gode.desktop.model.ModelConfigurationService models) {
        return models.current().settings();
    }
    @Bean SkillSettings skillSettings() { return SkillSettings.fromEnvironment(System.getenv()); }
    @Bean ModelContextRegistry modelContextRegistry() { return new ModelContextRegistry(); }
    @Bean SkillRegistry skillRegistry(SkillSettings settings, ObjectMapper json) {
        return new SkillRegistry(settings.maxEntries(), new com.gode.infrastructure.adapter.skill.FileSkillStateStore(settings.root(), json));
    }
    @Bean SkillLibraryController skillLibraryController(SkillRegistry skills) { return new SkillLibraryController(skills); }
    @Bean ObjectMapper loopObjectMapper() { return new ObjectMapper(); }
    @Bean(destroyMethod = "close") ISessionHistoryQuery sessionHistoryQuery(ISessionRepository store) {
        return new SqliteSessionHistoryQuery(
                WorkbenchPaths.dataDirectory(System.getenv(), "GODE_HISTORY_INDEX_DIR", "search").resolve("session-search.db"),
                store.identity(), store);
    }
    @Bean SessionRuntimeRegistry sessionRuntimeRegistry() { return new SessionRuntimeRegistry(); }
    @Bean SessionTaskService sessionTaskService(SessionRuntimeRegistry sessions) { return new SessionTaskService(sessions); }
    @Bean ToolApprovalService toolApprovalService(SessionRuntimeRegistry sessions, PluginManager owner,
            com.gode.domain.agent.service.runtime.plugin.service.HarnessServices services) {
        return new ToolApprovalService(sessions, services.require(com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices.TELEMETRY));
    }
    @Bean com.gode.domain.agent.service.runtime.interaction.UserQuestionService userQuestionService(SessionRuntimeRegistry sessions,
            PluginManager owner, com.gode.domain.agent.service.runtime.plugin.service.HarnessServices services) {
        return new com.gode.domain.agent.service.runtime.interaction.UserQuestionService(sessions,
                services.require(com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices.TELEMETRY));
    }
    @Bean AgentRegistry agentRegistry() { return new AgentRegistry(); }
    @Bean AgentLoopPlugin reactLoopPlugin() { return new ReactLoopPlugin(); }
    @Bean InMemoryToolRegistry toolRegistry() { return new InMemoryToolRegistry(); }
    @Bean DesktopLearningBridge desktopLearningBridge() { return new DesktopLearningBridge(); }
    @Bean(destroyMethod = "close") DesktopEditorBridge desktopEditorBridge() { return new DesktopEditorBridge(); }
    @Bean IToolOutputStore toolOutputStore(LoopChatSettings settings, ObjectMapper json) {
        return new FileToolOutputStore(settings.sessionRoot(), json);
    }
    @Bean H2MistakeBookRepository mistakeBookRepository(ObjectMapper json) throws Exception {
        return new H2MistakeBookRepository(WorkbenchPaths.dataDirectory(System.getenv(), "GODE_LEARNING_DATA_DIR", "learning"), json);
    }
    @Bean MistakeBookService mistakeBookService(H2MistakeBookRepository repository) { return new MistakeBookService(repository); }
    @Bean MistakeBookController mistakeBookController(MistakeBookService service, ObjectMapper json) { return new MistakeBookController(service, json); }
    @Bean(destroyMethod = "close") FileWorkbenchPluginRepository workbenchPluginRepository(ObjectMapper json) throws Exception {
        return new FileWorkbenchPluginRepository(WorkbenchPaths.dataDirectory(System.getenv(), "GODE_PLUGIN_ROOT", "plugins"), json);
    }
    @Bean WorkbenchPluginService workbenchPluginService(IWorkbenchPluginRepository repository) {
        return new WorkbenchPluginService(repository);
    }
    @Bean WorkbenchPluginController workbenchPluginController(WorkbenchPluginService service) {
        return new WorkbenchPluginController(service);
    }
    @Bean ToolExecutionListenerRegistry toolListeners() { return new ToolExecutionListenerRegistry(); }
    @Bean ToolInterceptorRegistry toolInterceptors() { return new ToolInterceptorRegistry(); }
    @Bean(destroyMethod = "close") PluginAssembly desktopAgentPlugins(ObjectMapper json, WorkbenchPluginService workbenchPlugins,
            MistakeBookService mistakes, DesktopLearningBridge learning,
            IToolOutputStore outputs, SessionTaskService tasks,
            SkillRegistry skills, SkillSettings skillSettings, SessionRuntimeRegistry sessions,
            ISessionHistoryQuery history, DesktopEditorBridge editor,
            com.gode.domain.learning.recommend.service.PracticeRecommendationService recommendations,
            List<AgentLoopPlugin> loopProviders,
            @org.springframework.beans.factory.annotation.Value("${gode.agent.loop:react-loop}") String loopId,
            PluginManager manager, com.gode.domain.agent.service.runtime.interaction.UserQuestionService questions,
            PluginCatalog catalog, PluginLoadPlan plan, HarnessServices services, AgentRegistry agents, ToolApprovalService approvals, ISessionRepository store) throws Exception {
        for (var loop : loopProviders) catalog.register(new PluginCatalog.Definition(loop.id(), Set.of(), config -> {
            HarnessPluginSettings.noConfig(config); return loop;
        }));
        register(catalog, "tool-echo", () -> new EchoToolPlugin(json));
        register(catalog, "tool-execution-log", ToolExecutionLogPlugin::new);
        register(catalog, "session-history", () -> new SessionHistoryPlugin(history, sessions, json));
        register(catalog, "editor-tools", () -> new EditorToolsPlugin(editor, json));
        var workbenchTool = new WorkbenchPluginTool(workbenchPlugins, json);
        register(catalog, workbenchTool.id(), () -> workbenchTool);
        register(catalog, "learning-tools", () -> new LearningToolsPlugin(mistakes, learning, learning, json,
                flag("GODE_AGENT_LEARNING_READ_ONLY", false)));
        register(catalog, "learning-practice", () -> new com.gode.infrastructure.adapter.learning.tool.LearningPracticePlugin(recommendations, learning, json));
        register(catalog, "tool-result-size", () -> new ToolResultSizePlugin(outputs, json,
                Integer.parseInt(System.getenv().getOrDefault("GODE_TOOL_RESULT_MAX_TOKENS", "4096"))));
        register(catalog, "task-and-approval", () -> new TaskAndApprovalPlugin(tasks, json, flag("GODE_AGENT_WRITE_APPROVAL", true)));
        register(catalog, "user-questions", () -> new com.gode.domain.agent.service.runtime.plugin.builtin.UserQuestionsPlugin(questions, json));
        register(catalog, "skills", () -> {
            try { java.nio.file.Files.createDirectories(skillSettings.root()); }
            catch (java.io.IOException failure) { throw new IllegalStateException("Cannot create Skill directory", failure); }
            return new SkillPlugin(skills, List.of(
                    new FileSkillProvider(skillSettings.root(), skillSettings.maxEntries(), skillSettings.maxFileBytes()),
                    new ClasspathSkillProvider(getClass().getClassLoader(), List.of("leetcode-coach", "leetcode-review"), skillSettings.maxFileBytes())), sessions, json,
                    new FileSkillFileStore(skillSettings.root(), skillSettings.maxEntries(), skillSettings.maxFileBytes()), skillSettings.maxFileBytes());
        });
        catalog.register(new PluginCatalog.Definition("subagents", Set.of(SubagentsPlugin.SERVICE), config ->
                new SubagentsPlugin(() -> HarnessPluginSettings.subagents(config, agents,
                        services.require(RuntimeServices.CHILD_SESSIONS), sessions, json, approvals), json)));
        plan.validate(catalog);
        var roots = new java.util.ArrayList<>(List.of("tool-echo", "tool-execution-log", "session-history", "editor-tools",
                workbenchTool.id(), "learning-tools", "learning-practice", "tool-result-size", "task-and-approval", "user-questions", "skills", "subagents"));
        for (var entry : plan.entries().entrySet()) if (entry.getValue().enabled() && !roots.contains(entry.getKey())
                && !manager.installed().contains(entry.getKey()) && !entry.getKey().equals(loopId)) roots.add(entry.getKey());
        roots.add(loopId);
        var assembly = new ConfiguredPluginLoader(manager, services, catalog, plan).load(roots,
                Set.of(loopId, "tool-result-size", "task-and-approval"), Set.of());
        System.out.println("[plugins] started=" + manager.installed());
        return assembly;
    }
    private static void register(PluginCatalog catalog, String id, java.util.function.Supplier<com.gode.domain.agent.service.runtime.plugin.HarnessPlugin> factory) {
        catalog.register(new PluginCatalog.Definition(id, Set.of(), config -> {
            HarnessPluginSettings.noConfig(config); return factory.get();
        }));
    }
    private static boolean flag(String key, boolean fallback) {
        String value = System.getenv().getOrDefault(key, Boolean.toString(fallback));
        if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) throw new IllegalArgumentException(key + " must be true or false");
        return Boolean.parseBoolean(value);
    }
    @Bean(destroyMethod = "close") AgentCapabilityScope agentCapabilities(InMemoryToolRegistry tools,
            ModelContextRegistry prompts, ToolExecutionListenerRegistry listeners, ToolInterceptorRegistry interceptors) {
        return new AgentCapabilityScope(tools, prompts, listeners, interceptors);
    }
    @Bean ScopedAgentFactory scopedAgentFactory(AgentCapabilityScope root, AgentRegistry agents, ObjectMapper json,
            ToolApprovalService approvals, PluginAssembly plugins, PluginLoadPlan plan, HarnessServices services) {
        return new ScopedAgentFactory(root, agents, json, approvals,
                plan.enabled("subagents") ? services.require(SubagentsPlugin.SERVICE) : null);
    }
    @Bean ILlmRuntimePort loopLlm(com.gode.desktop.model.ModelConfigurationService models) {
        return models.current().runtime();
    }
    @Bean IToolRuntimePort loopTools(InMemoryToolRegistry registry, ToolExecutionListenerRegistry listeners,
            PluginAssembly plugins, ObjectMapper json, ToolInterceptorRegistry interceptors, ToolApprovalService approvals) {
        return new com.gode.domain.agent.service.runtime.tool.DefaultToolRuntime(registry, json, listeners, interceptors, approvals);
    }
    @Bean(initMethod = "start", destroyMethod = "close") DesktopChatServer desktopChatServer(LoopChatSettings settings,
            ILlmRuntimePort llm, IToolRuntimePort tools, ISessionRepository store, WorkbenchPluginController plugins,
            MistakeBookController mistakes, DesktopLearningBridge learning, IToolOutputStore outputs,
            SessionRuntimeRegistry sessions, ToolApprovalService approvals, ModelContextRegistry modelContexts,
            SkillLibraryController skills, DesktopEditorBridge editor,
            com.gode.desktop.model.ModelConfigurationService models, com.gode.trigger.http.LearningCoachController coach,
            com.gode.domain.learning.memory.service.LearningMemoryService memories,
            com.gode.domain.learning.coach.service.FollowUpSuggestionService suggestions, AgentRegistry agents,
            com.gode.domain.agent.service.runtime.interaction.UserQuestionService questions, ScopedAgentFactory scopedAgents) throws Exception {
        var server = new DesktopChatServer(settings.port(), settings.token(), settings.loop(), settings.compaction(), llm, tools, store, plugins, mistakes, learning, outputs, sessions, approvals, modelContexts, skills, editor, agents);
        server.agentSessionFactory(scopedAgents);
        server.modelConfiguration(models);
        server.userQuestions(questions);
        server.learningCoach(coach, memories, suggestions);
        return server;
    }
    @Bean(initMethod = "start", destroyMethod = "close") CatalogServer catalogServer(ObjectMapper json) throws Exception {
        int port = Integer.parseInt(System.getenv().getOrDefault("GODE_CATALOG_PORT", "8092"));
        if (port > 65535 || (port < 1024 && !(port == 0 && "true".equals(System.getenv("GODE_DESKTOP_MANAGED")))))
            throw new IllegalArgumentException("GODE_CATALOG_PORT 配置错误");
        return new CatalogServer(WorkbenchPaths.dataDirectory(System.getenv(), "GODE_CATALOG_DATA_DIR", "catalog"), port, json);
    }
    @Bean(destroyMethod = "close") BackendConnectionFile backendConnectionFile(DesktopChatServer chat,
            CatalogServer catalog, LoopChatSettings settings, ObjectMapper json) throws Exception {
        var connection = new BackendConnectionFile(WorkbenchPaths.connectionFile(System.getenv()), settings.token(),
                chat.port(), catalog.port(), json);
        System.out.println("[backend] 聊天端口=" + chat.port() + "，题库端口=" + catalog.port());
        System.out.println("[backend] 会话日志=" + settings.sessionRoot());
        return connection;
    }
}
