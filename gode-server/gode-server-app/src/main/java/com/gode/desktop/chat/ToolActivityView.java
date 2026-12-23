package com.gode.desktop.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 桌面工具卡片的只读投影；不改写模型结果或持久化事件。 */
public final class ToolActivityView {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int PREVIEW_LIMIT = 4000;
    private static final Set<String> PRIVATE_KEYS = Set.of(
            "cookie", "setcookie", "authorization", "apikey", "token", "accesstoken",
            "refreshtoken", "password", "secret", "leetcodesession", "csrftoken");
    private static final Pattern BEARER = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/=-]+");

    private ToolActivityView() {}

    public static Map<String, Object> frame(ToolCallBlock call, String result, String errorCode,
            long startedAt, Long durationMs, boolean interrupted) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("type", "tool");
        value.put("id", "tool-" + call.id());
        value.put("role", "tool");
        value.put("name", call.name());
        value.put("text", call.name());
        value.put("arguments", preview(call.arguments()));
        // 正文预览可能被截断；操作和题目单独投影，避免卡片标题随之丢失。
        try {
            JsonNode args = JSON.readTree(call.arguments());
            value.put("action", shortText(args.path("action").asText("")));
            String target = args.path("problemSlug").asText("");
            if (target.isBlank()) target = args.path("draft").path("title").asText("");
            if (target.isBlank()) target = args.path("draft").path("problemSlug").asText("");
            if (target.isBlank() && (call.name().equals("skill") || call.name().equals("read_skill_resource") || call.name().equals("write_skill"))) target = args.path("name").asText("");
            if (target.isBlank() && call.name().equals("session_search")) target = args.path("query").asText("");
            if (target.isBlank() && call.name().equals("propose_editor_edit")) target = args.path("summary").asText("");
            if (target.isBlank() && call.name().equals("session_event_read")) target = args.path("sessionId").asText("") + " · #" + args.path("seq").asText("");
            value.put("target", shortText(target));
        } catch (Exception ignored) { /* 参数解析失败仍展示真实工具名称。 */ }
        value.put("startedAt", startedAt);
        value.put("status", interrupted ? "interrupted" : status(result, errorCode));
        if (durationMs != null) value.put("durationMs", Math.max(0, durationMs));
        if (result != null) value.put("result", preview(result));
        if (errorCode != null) value.put("errorCode", errorCode);
        return value;
    }

    private static String status(String result, String code) {
        if (result == null) return "running";
        if (code == null) return "success";
        if (code.equals("TOOL_OUTCOME_UNKNOWN")) return "unknown";
        if (code.equals("TOOL_NOT_DISPATCHED")) return "skipped";
        if (code.contains("ABORT") || code.contains("CANCEL")) return "cancelled";
        if (Set.of("TOOL_EXECUTION_DENIED", "TOOL_APPROVAL_UNAVAILABLE", "TOOL_RESULT_BLOCKED").contains(code)) return "blocked";
        return "error";
    }

    private static String shortText(String value) {
        return value.codePointCount(0, value.length()) <= 120 ? value
                : value.substring(0, value.offsetByCodePoints(0, 120)) + "…";
    }

    /** 历史 ToolResult 只存错误标记和正文；已知运行层错误码保留在正文前缀中。 */
    public static String persistedErrorCode(String result, boolean error) {
        if (!error) return null;
        var prefix = Pattern.compile("^([A-Z][A-Z0-9_]{0,99}):").matcher(result);
        if (prefix.find()) return prefix.group(1);
        return "TOOL_ERROR";
    }

    private static String preview(String raw) {
        if (raw == null) return "";
        String text = raw;
        try {
            JsonNode tree = JSON.readTree(raw);
            redact(tree);
            text = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(tree);
        } catch (Exception ignored) { /* 非 JSON 的工具正文作为纯文本展示。 */ }
        text = BEARER.matcher(text).replaceAll("Bearer [已隐藏]");
        int count = text.codePointCount(0, text.length());
        if (count <= PREVIEW_LIMIT) return text;
        int head = PREVIEW_LIMIT / 2, tail = PREVIEW_LIMIT - head;
        return text.substring(0, text.offsetByCodePoints(0, head))
                + "\n…（页面预览已截断，完整内容参见会话日志或正文中的恢复提示）…\n"
                + text.substring(text.offsetByCodePoints(0, count - tail));
    }

    private static void redact(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.fields().forEachRemaining(field -> {
                String key = field.getKey().replaceAll("[^A-Za-z]", "").toLowerCase(java.util.Locale.ROOT);
                if (PRIVATE_KEYS.contains(key)) object.put(field.getKey(), "[已隐藏]");
                else redact(field.getValue());
            });
        } else if (node != null && node.isArray()) node.forEach(ToolActivityView::redact);
    }
}
