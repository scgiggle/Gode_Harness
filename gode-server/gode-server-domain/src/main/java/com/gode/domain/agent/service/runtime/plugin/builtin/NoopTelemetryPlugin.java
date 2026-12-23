package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices;

/** 无监控部署或独立领域测试使用的明确提供方。 */
public final class NoopTelemetryPlugin implements HarnessPlugin {
    public String id() { return "telemetry-noop"; }
    public void apply(PluginContext context) { context.provide(RuntimeServices.TELEMETRY, IRuntimeTelemetry.NOOP); }
}
