package com.gode.domain.agent.service.runtime.plugin;

import com.gode.domain.agent.service.runtime.tool.InMemoryToolRegistry;
import com.gode.domain.agent.service.runtime.tool.RuntimeTool;
import com.gode.domain.agent.service.runtime.tool.ToolExecutionListener;
import com.gode.domain.agent.service.runtime.tool.ToolExecutionListenerRegistry;
import com.gode.domain.agent.service.runtime.tool.ToolRegistration;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolExecutionInterceptor;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.gode.domain.agent.service.runtime.context.ModelContextContributor;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;

import java.util.Objects;
import java.util.function.Supplier;
import com.gode.domain.agent.service.runtime.agent.AgentFactory;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.plugin.service.HarnessServices;
import com.gode.domain.agent.service.runtime.plugin.service.ServiceKey;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;

/**
 * 为一个插件提供能力注册、执行监听与资源清理入口。
 */
public final class PluginContext implements AutoCloseable {

    /** 工具登记到这个注册表中。 */
    private final InMemoryToolRegistry registry;

    private final ToolExecutionListenerRegistry listenerRegistry;
    private final ToolInterceptorRegistry interceptorRegistry;
    private final ModelContextRegistry modelContexts;
    private final AgentRegistry agents;
    private final HarnessServices services;
    private final String owner;
    private final Set<ServiceKey<?>> imports;
    private final Map<ServiceKey<?>, Object> pendingServices = new LinkedHashMap<>();
    private final PluginCleanupScope exports = new PluginCleanupScope();

    /** 工具撤销、监听器撤销和其他清理动作使用同一份清单。 */
    private final PluginCleanupScope scope =
            new PluginCleanupScope();
    private final PluginCleanupScope factories = new PluginCleanupScope();
    private AgentFactory pendingFactory;
    private boolean activated;
    private boolean closed;

    /** 保留原有调用方式，使用独立的监听器注册表。 */
    public PluginContext(InMemoryToolRegistry registry) {
        this(registry, new ToolExecutionListenerRegistry());
    }

    /** 注入注册表；工具执行通知方需要共享同一个监听器注册表。 */
    public PluginContext(
            InMemoryToolRegistry registry,
            ToolExecutionListenerRegistry listenerRegistry
    ) {
        this(registry, listenerRegistry, new ToolInterceptorRegistry());
    }

    public PluginContext(InMemoryToolRegistry registry, ToolExecutionListenerRegistry listenerRegistry,
            ToolInterceptorRegistry interceptorRegistry) {
        this(registry, listenerRegistry, interceptorRegistry, new ModelContextRegistry());
    }

    public PluginContext(InMemoryToolRegistry registry, ToolExecutionListenerRegistry listenerRegistry,
            ToolInterceptorRegistry interceptorRegistry, ModelContextRegistry modelContexts) {
        this(registry, listenerRegistry, interceptorRegistry, modelContexts, new AgentRegistry());
    }

    public PluginContext(InMemoryToolRegistry registry, ToolExecutionListenerRegistry listenerRegistry,
            ToolInterceptorRegistry interceptorRegistry, ModelContextRegistry modelContexts, AgentRegistry agents) {
        this(registry, listenerRegistry, interceptorRegistry, modelContexts, agents, new HarnessServices(), "standalone", Set.of());
    }

    PluginContext(InMemoryToolRegistry registry, ToolExecutionListenerRegistry listenerRegistry,
            ToolInterceptorRegistry interceptorRegistry, ModelContextRegistry modelContexts, AgentRegistry agents,
            HarnessServices services, String owner, Set<ServiceKey<?>> imports) {
        this.registry = Objects.requireNonNull(
                registry,
                "registry"
        );
        this.listenerRegistry = Objects.requireNonNull(
                listenerRegistry,
                "listenerRegistry"
        );
        this.interceptorRegistry = Objects.requireNonNull(interceptorRegistry, "interceptorRegistry");
        this.modelContexts = Objects.requireNonNull(modelContexts, "modelContexts");
        this.agents = Objects.requireNonNull(agents, "agents");
        this.services = Objects.requireNonNull(services);
        this.owner = Objects.requireNonNull(owner);
        this.imports = Set.copyOf(imports);
    }

    /** 装配阶段声明服务；全部导出通过验证后一次性发布，失败不暴露部分服务。 */
    public synchronized <T> void provide(ServiceKey<T> key, T value) {
        Objects.requireNonNull(key); Objects.requireNonNull(value);
        if (closed || activated) throw new IllegalStateException("Declare services during plugin setup");
        if (!key.type().isInstance(value)) throw new IllegalArgumentException("Invalid service type: " + key.name());
        if (pendingServices.keySet().stream().anyMatch(existing -> existing.name().equals(key.name())))
            throw new IllegalStateException("Plugin already declared service: " + key.name());
        pendingServices.put(key, value);
    }

    /** 只允许读取已声明的服务依赖，避免隐藏依赖破坏停用顺序。 */
    public <T> T require(ServiceKey<T> key) {
        if (!imports.contains(key)) throw new IllegalStateException("Declare requiredServices before consuming: " + key.name());
        synchronized (this) { if (closed) throw new IllegalStateException("Plugin context is closed"); }
        return services.require(key);
    }

    /** 在装配阶段声明唯一工厂；完整装配成功后由管理器发布，停用时先收尾 Agent。 */
    public synchronized void registerAgentFactory(AgentFactory factory) {
        Objects.requireNonNull(factory, "factory");
        if (closed || activated) throw new IllegalStateException("Declare the Agent factory during plugin setup");
        if (pendingFactory != null) throw new IllegalStateException("Plugin already declared an Agent factory");
        pendingFactory = factory;
    }

    /** 不在 plugin.apply 结束前向其他组件暴露执行工厂。 */
    void activate() {
        AgentFactory factory;
        Map<ServiceKey<?>, Object> declarations;
        synchronized (this) {
            if (closed) throw new IllegalStateException("Plugin context is closed");
            activated = true;
            factory = pendingFactory;
            declarations = Map.copyOf(pendingServices);
        }
        exports.onDispose(services.publish(owner, declarations));
        if (factory != null) factories.onDispose(agents.registerFactory(factory));
    }

    /** 注册工具，并自动接管这次注册的清理责任。 */
    public ToolRegistration register(RuntimeTool tool) {
        ToolRegistration registration = registry.register(tool);

        scope.onDispose(registration::close);

        return registration;
    }

    /**
     * 注册监听器，并在当前插件清理时自动撤销注册。
     * 返回的动作可提前撤销本次注册；撤销不等待正在执行的回调结束。
     */
    public Runnable onToolExecution(ToolExecutionListener listener) {
        Runnable unregister = listenerRegistry.register(listener);

        onDispose(unregister);

        return unregister;
    }

    /** 注册执行策略，插件停止或装配失败时自动撤销；独立于只读监听。 */
    public Runnable interceptTools(ToolExecutionInterceptor interceptor) {
        Runnable unregister = interceptorRegistry.register(interceptor);
        onDispose(unregister);
        return unregister;
    }

    /** 注册请求前上下文扩展；Loop 需共享同一 ModelContextRegistry。 */
    public Runnable beforeModel(ModelContextContributor contributor) {
        Runnable unregister = modelContexts.register(contributor);
        onDispose(unregister);
        return unregister;
    }

    /** 精确身份检查，避免同名工具替换后仍发布旧插件的调用指引。 */
    public Runnable beforeModel(String section, ModelContextContributor contributor) {
        Runnable unregister = modelContexts.register(section, contributor);
        onDispose(unregister);
        return unregister;
    }

    public boolean isRegistered(RuntimeTool tool) {
        return registry.lookup(tool.schema().name()).orElse(null) == tool;
    }

    /** 登记插件停止或启动失败时需要执行的清理动作。 */
    public void onDispose(Runnable cleanup) {
        scope.onDispose(cleanup);
    }

    /**
     * 立即执行初始化，并登记它返回的同步清理动作。
     * 初始化在返回清理动作之前失败时，需自行清理已创建的资源。
     * 若上下文已经关闭，初始化仍会执行，随后立即清理并拒绝接管。
     */
    public void effect(Supplier<Runnable> setup) {
        Objects.requireNonNull(setup, "setup");

        Runnable cleanup = Objects.requireNonNull(
                setup.get(),
                "setup must return a cleanup action"
        );

        onDispose(cleanup);
    }

    /** 逆序执行当前插件登记的工具撤销、监听器撤销和其他清理动作。 */
    @Override
    public void close() {
        synchronized (this) { closed = true; }
        Throwable failure = null;
        try { factories.close(); }
        catch (RuntimeException | Error cleanup) { failure = cleanup; }
        try { exports.close(); }
        catch (RuntimeException | Error cleanup) {
            if (failure == null) failure = cleanup;
            else if (failure != cleanup) failure.addSuppressed(cleanup);
        }
        try { scope.close(); }
        catch (RuntimeException | Error cleanup) {
            if (failure == null) failure = cleanup;
            else if (failure != cleanup) failure.addSuppressed(cleanup);
        }
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof Error error) throw error;
    }
}
