package com.gode.trigger.http;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.workbench.plugin.service.WorkbenchPluginService;
import java.util.Map;

/** 桌面插件请求适配；认证及 HTTP 传输由应用的本机桥接统一处理。 */
public final class WorkbenchPluginController {
    private final WorkbenchPluginService service;
    public WorkbenchPluginController(WorkbenchPluginService service) { this.service = service; }

    public Object handle(String route, JsonNode body) {
        return switch (route) {
            case "/api/chat/plugins/list" -> Map.of("plugins", service.list());
            case "/api/chat/plugins/get" -> service.get(text(body, "id"));
            case "/api/chat/plugins/enable" -> service.setEnabled(text(body, "id"), true);
            case "/api/chat/plugins/disable" -> service.setEnabled(text(body, "id"), false);
            case "/api/chat/plugins/remove" -> { service.remove(text(body, "id")); yield Map.of("ok", true); }
            case "/api/chat/plugins/report" -> {
                service.report(text(body, "id"), text(body, "revision"), text(body, "status"), body.path("error").asText(""));
                yield Map.of("ok", true);
            }
            default -> throw new IllegalArgumentException("未知插件接口");
        };
    }

    private static String text(JsonNode body, String key) {
        if (!body.path(key).isTextual()) throw new IllegalArgumentException("缺少插件参数：" + key);
        return body.get(key).textValue();
    }
}
