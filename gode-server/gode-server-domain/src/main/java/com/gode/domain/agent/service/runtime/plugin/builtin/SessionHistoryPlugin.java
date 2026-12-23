package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.ISessionHistoryQuery;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import com.gode.domain.agent.service.runtime.session.query.SessionHistoryTool;

/** 插件仅负责检索工具的注册和撤销；索引连接由 Spring 管理。 */
public record SessionHistoryPlugin(ISessionHistoryQuery history, SessionRuntimeRegistry sessions, ObjectMapper json) implements HarnessPlugin {
    public String id() { return "session-history"; }
    public void apply(PluginContext context) {
        context.register(new SessionHistoryTool(true, history, sessions, json));
        context.register(new SessionHistoryTool(false, history, sessions, json));
    }
}
