package com.gode.domain.agent.service.runtime.agent;

import com.gode.domain.agent.service.runtime.plugin.HarnessPlugin;

/** 可供应用配置选择的执行流程插件；apply 时通过上下文注册一个 AgentFactory。 */
public interface AgentLoopPlugin extends HarnessPlugin {}
