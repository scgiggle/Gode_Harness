package com.gode.infrastructure.adapter.telemetry.modelcall;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;

/** 有界复制而非修改请求。结构化凭据和常见明文凭据脱敏；不承诺识别任意自然语言秘密。 */
final class ModelCallSnapshotSanitizer {
    record Snapshot(JsonNode value, boolean truncated, boolean redacted) {}
    private static final Set<String> SECRET_KEYS = Set.of("apikey", "authorization", "cookie", "setcookie",
            "password", "secret", "token", "accesstoken", "refreshtoken", "leetcodesession", "csrftoken");
    private static final Pattern AUTH = Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern KEY = Pattern.compile("\\bsk-[A-Za-z0-9_-]{12,}");
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?i)((?:api[_-]?key|authorization|(?:set[-_])?cookie|password|secret|access[_-]?token|refresh[_-]?token|token|leetcode[_-]?session|csrf[_-]?token)[\\\"']?\\s*[:=]\\s*[\\\"']?)([^\\s,;\\\"'&}]+)");
    private final ObjectMapper json;
    private int remaining;
    private int nodes;
    private boolean truncated;
    private boolean redacted;

    private ModelCallSnapshotSanitizer(ObjectMapper json, int bytes) { this.json = json; this.remaining = bytes; }
    static Snapshot copy(ObjectMapper json, JsonNode source, int bytes) {
        var copy = new ModelCallSnapshotSanitizer(json, bytes);
        var value = copy.visit(source, "", 0);
        return new Snapshot(value, copy.truncated, copy.redacted);
    }
    private JsonNode visit(JsonNode value, String key, int depth) {
        if (depth > 24 || nodes++ >= 4096 || remaining < 64) {
            truncated = true; return TextNode.valueOf("[OMITTED: record size limit]");
        }
        remaining -= 32;
        if (SECRET_KEYS.contains(key.replaceAll("[-_]", "").toLowerCase(Locale.ROOT))) {
            redacted = true; return TextNode.valueOf("[REDACTED]");
        }
        if (value == null || value.isNull()) return NullNode.instance;
        if (value.isObject()) {
            var result = json.createObjectNode(); var fields = value.fields();
            while (fields.hasNext()) {
                if (remaining < 128 || nodes >= 4096) { truncated = true; result.put("__record_truncated__", true); break; }
                var field = fields.next();
                String name = field.getKey();
                if (name.length() > 128) { name = name.substring(0, 128); truncated = true; }
                remaining -= name.length() * 6;
                result.set(name, visit(field.getValue(), field.getKey(), depth + 1));
            }
            return result;
        }
        if (value.isArray()) {
            var result = json.createArrayNode();
            for (var item : value) {
                if (remaining < 128 || nodes >= 4096) { truncated = true; result.add("[OMITTED: record size limit]"); break; }
                result.add(visit(item, "", depth + 1));
            }
            return result;
        }
        if (!value.isTextual()) return value.deepCopy();
        String text = value.textValue();
        int limit = Math.max(0, Math.min(32768, remaining / 6));
        if (text.length() > limit) {
            text = text.substring(0, limit); truncated = true;
            if (!text.isEmpty() && Character.isHighSurrogate(text.charAt(text.length() - 1))) text = text.substring(0, text.length() - 1);
        }
        // 工具参数在 wire body 中是 JSON 字符串，递归脱敏后仍保留字符串类型。
        if (key.equals("arguments") && text.stripLeading().startsWith("{")) {
            try {
                JsonNode parsed = json.readTree(text);
                if (parsed != null && parsed.isObject()) return TextNode.valueOf(visit(parsed, "", depth + 1).toString());
            } catch (java.io.IOException ignored) { /* 部分参数可能尚不是完整 JSON，继续按文本脱敏。 */ }
        }
        String cleaned = ASSIGNMENT.matcher(KEY.matcher(AUTH.matcher(text).replaceAll("$1 [REDACTED]")).replaceAll("[REDACTED]")).replaceAll("$1[REDACTED]");
        redacted |= !cleaned.equals(text);
        remaining -= cleaned.length() * 6;
        return TextNode.valueOf(cleaned);
    }
}
