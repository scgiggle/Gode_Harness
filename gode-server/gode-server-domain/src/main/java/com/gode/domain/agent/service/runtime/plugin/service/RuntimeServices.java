package com.gode.domain.agent.service.runtime.plugin.service;

import com.gode.domain.agent.adapter.port.*;

/** 后端可替换能力的公共定义；消费者依赖接口，具体插件负责提供实现。 */
public final class RuntimeServices {
    private RuntimeServices() {}
    public static final ServiceKey<ILlmRuntimeFactory> MODEL = new ServiceKey<>("llm.runtime-factory", ILlmRuntimeFactory.class);
    public static final ServiceKey<ISessionRepository> SESSIONS = new ServiceKey<>("session.repository", ISessionRepository.class);
    public static final ServiceKey<ISessionRepository> CHILD_SESSIONS = new ServiceKey<>("session.child-repository", ISessionRepository.class);
    public static final ServiceKey<ICompactionFactory> COMPACTION = new ServiceKey<>("context.compaction-factory", ICompactionFactory.class);
    public static final ServiceKey<IRuntimeTelemetry> TELEMETRY = new ServiceKey<>("runtime.telemetry", IRuntimeTelemetry.class);
}
