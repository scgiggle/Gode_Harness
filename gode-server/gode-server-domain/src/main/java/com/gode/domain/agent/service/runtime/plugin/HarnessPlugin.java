package com.gode.domain.agent.service.runtime.plugin;

/**
 * Harness 插件定义；工具、Loop 和策略通过同一生命周期注册。
 */
public interface HarnessPlugin {

    /** 插件的唯一标识。 */
    String id();

    /** 必须已经成功启动的插件 ID；依赖存续期间不能单独停止提供方。 */
    default java.util.Set<String> dependencies() { return java.util.Set.of(); }

    /** 声明消费的能力；管理器将其提供方计入插件依赖，缺失时在 apply 前失败。 */
    default java.util.Set<com.gode.domain.agent.service.runtime.plugin.service.ServiceKey<?>> requiredServices() {
        return java.util.Set.of();
    }

    /**
     * 装配插件，所有注册和资源都应交给上下文清理。
     */
    void apply(PluginContext context) throws Exception;
}
