package com.gode.infrastructure.adapter.telemetry;

import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices;
import com.gode.domain.agent.service.runtime.telemetry.SafeRuntimeTelemetry;
import com.gode.infrastructure.adapter.telemetry.modelcall.*;

/** 监控资源与插件同生共灭；先关闭消费它的 Loop，再排空队列并释放 SDK。 */
public record OpenTelemetryPlugin(OtelSettings settings, ModelCallRecordSettings recordSettings) implements HarnessPlugin {
    public OpenTelemetryPlugin(OtelSettings settings) {
        this(settings, ModelCallRecordSettings.disabled(java.nio.file.Path.of(".")));
    }
    public String id() { return "opentelemetry"; }
    public void apply(PluginContext context) {
        if (!settings.enabled()) {
            context.provide(RuntimeServices.TELEMETRY, IRuntimeTelemetry.NOOP);
            return;
        }
        var records = new LocalModelCallRecords(recordSettings, new com.fasterxml.jackson.databind.ObjectMapper());
        context.onDispose(records::close);
        var telemetry = OtelRuntimeTelemetry.create(settings, records);
        context.onDispose(telemetry::close);
        context.provide(RuntimeServices.TELEMETRY, SafeRuntimeTelemetry.wrap(telemetry));
        System.getLogger(getClass().getName()).log(System.Logger.Level.INFO,
                "OpenTelemetry enabled: OTLP/HTTP traces and metrics; message contents excluded");
    }
}
