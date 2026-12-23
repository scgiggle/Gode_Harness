package com.gode.domain.agent.adapter.port;

/** 为指定会话及模型路由创建压缩策略，摘要器不能在不同会话间共享可变状态。 */
@FunctionalInterface
public interface ICompactionFactory {
    IContextCompaction create(ILlmRuntimePort llm, String sessionId, String provider, String model, int summaryMaxTokens);
}
