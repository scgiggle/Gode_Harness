package com.gode.domain.agent.service.runtime.agent;

/** 插件提供的执行器工厂；创建阶段只装配，不调用模型或执行工具。 */
@FunctionalInterface
public interface AgentFactory {
    /** 失败时由实现清理尚未返回的资源；成功后资源交由 AgentHandle 接管。 */
    AgentDriver create(AgentCreation creation);
}
