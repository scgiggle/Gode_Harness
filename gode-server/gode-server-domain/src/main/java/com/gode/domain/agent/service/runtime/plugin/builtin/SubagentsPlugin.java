package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.subagent.*;

/** The plugin owns the worker/deadline pools and stops children before its shared dependencies. */
public record SubagentsPlugin(java.util.function.Supplier<SubagentService> factory, ObjectMapper json) implements HarnessPlugin {
    public static final ServiceKey<SubagentService> SERVICE = new ServiceKey<>("subagents", SubagentService.class);
    public String id() { return "subagents"; }
    public java.util.Set<ServiceKey<?>> requiredServices() { return java.util.Set.of(RuntimeServices.CHILD_SESSIONS); }
    public void apply(PluginContext context) {
        context.require(RuntimeServices.CHILD_SESSIONS);
        var service = factory.get();
        context.onDispose(service::close);
        context.provide(SERVICE, service);
        context.register(new SubagentTool(service, json));
        context.register(new ForkAgentTool(service, json));
    }
}
