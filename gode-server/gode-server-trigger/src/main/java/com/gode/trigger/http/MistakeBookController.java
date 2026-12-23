package com.gode.trigger.http;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.learning.mistake.model.MistakeDraft;
import com.gode.domain.learning.mistake.service.MistakeBookService;
import java.util.Map;

/** 只适配请求；本机桥接统一认证，账号只能由 Electron 主进程填写。 */
public final class MistakeBookController {
    private final MistakeBookService service;
    private final ObjectMapper json;
    public MistakeBookController(MistakeBookService service, ObjectMapper json) { this.service = service; this.json = json; }
    public Object handle(String action, String owner, JsonNode body) throws Exception {
        String id = body.path("id").asText("");
        JsonNode offset = body.path("offset");
        if (!offset.isMissingNode() && (!offset.isIntegralNumber() || !offset.canConvertToInt())) throw new IllegalArgumentException("分页参数错误");
        return switch (action) {
            case "list" -> service.list(owner, body.path("status").asText(""), body.path("keyword").asText(""), offset.asInt(0));
            case "get" -> service.get(owner, id, offset.asInt(0));
            case "save" -> service.save(owner, json.treeToValue(body.path("draft"), MistakeDraft.class), body.path("sourceId").asText(""), body.path("sourceSessionId").asText(""));
            case "status" -> service.setStatus(owner, id, body.path("status").asText(""));
            case "delete" -> { service.delete(owner, id); yield Map.of("deleted", true); }
            default -> throw new IllegalArgumentException("错题接口不存在");
        };
    }
}
