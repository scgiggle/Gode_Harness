package com.gode.domain.agent.service.runtime.subagent;

/** Spawn 从空上下文开始；Fork 继承创建时父会话的已结束轮次。 */
public enum SubagentMode {
    SPAWN, FORK
}
