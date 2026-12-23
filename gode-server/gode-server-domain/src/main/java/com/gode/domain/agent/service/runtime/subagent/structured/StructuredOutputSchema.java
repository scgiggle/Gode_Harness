package com.gode.domain.agent.service.runtime.subagent.structured;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 有界 JSON Schema 子集；不支持的约束直接拒绝，不能静默忽略。无远程引用或脚本。 */
public final class StructuredOutputSchema {
    private static final Set<String> TYPES = Set.of("object", "array", "string", "number", "integer", "boolean", "null");
    private final JsonNode schema;

    public StructuredOutputSchema(JsonNode schema) {
        this.schema = Objects.requireNonNull(schema).deepCopy();
        bounded(this.schema, 32768, "outputSchema");
        check(this.schema, "$", 0, new int[]{0});
        if (!this.schema.path("type").asText().equals("object")) fail("$", "根类型必须是 object");
    }

    public JsonNode json() { return schema.deepCopy(); }

    public void validate(JsonNode value) {
        Objects.requireNonNull(value);
        bounded(value, 131072, "structured result");
        validate(schema, value, "$", 0, new int[]{0});
    }

    private static void bounded(JsonNode node, int max, String name) {
        if (node.toString().getBytes(StandardCharsets.UTF_8).length > max)
            throw new IllegalArgumentException(name + " exceeds " + max + " UTF-8 bytes");
    }

    private static void check(JsonNode schema, String path, int depth, int[] nodes) {
        if (depth > 16 || ++nodes[0] > 512) fail(path, "Schema 层级或节点过多");
        if (!schema.isObject() || !schema.path("type").isTextual() || !TYPES.contains(schema.path("type").asText()))
            fail(path, "需要明确且受支持的 type");
        String type = schema.path("type").asText();
        Set<String> allowed = new HashSet<>(Set.of("type", "description", "title", "enum", "const"));
        switch (type) {
            case "object" -> allowed.addAll(Set.of("properties", "required", "additionalProperties"));
            case "array" -> allowed.addAll(Set.of("items", "minItems", "maxItems"));
            case "string" -> allowed.addAll(Set.of("minLength", "maxLength"));
            case "number", "integer" -> allowed.addAll(Set.of("minimum", "maximum"));
        }
        schema.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) fail(path, "不支持 Schema 字段: " + key); });
        for (String key : List.of("title", "description"))
            if (schema.has(key) && !schema.get(key).isTextual()) fail(path, key + " 必须是字符串");
        if (type.equals("object")) {
            if (schema.has("properties") && !schema.get("properties").isObject()) fail(path, "properties 必须是对象");
            var properties = schema.path("properties");
            properties.fields().forEachRemaining(entry -> check(entry.getValue(), path + "." + entry.getKey(), depth + 1, nodes));
            if (schema.has("required")) {
                var required = schema.get("required");
                if (!required.isArray()) fail(path, "required 必须是数组");
                Set<String> seen = new HashSet<>();
                for (var item : required) if (!item.isTextual() || !properties.has(item.asText()) || !seen.add(item.asText()))
                    fail(path, "required 必须引用已声明属性，且不能重复");
            }
            if (schema.has("additionalProperties") && !schema.get("additionalProperties").isBoolean())
                fail(path, "additionalProperties 仅支持布尔值");
        }
        if (type.equals("array")) {
            if (!schema.has("items")) fail(path, "array 必须声明 items");
            check(schema.get("items"), path + "[]", depth + 1, nodes);
            bounds(schema, path, "minItems", "maxItems", true);
        }
        if (type.equals("string")) bounds(schema, path, "minLength", "maxLength", true);
        if (type.equals("number") || type.equals("integer")) bounds(schema, path, "minimum", "maximum", false);
        if (schema.has("enum")) {
            if (!schema.get("enum").isArray() || schema.get("enum").isEmpty() || schema.get("enum").size() > 128)
                fail(path, "enum 需要 1..128 个值");
            var base = (com.fasterxml.jackson.databind.node.ObjectNode) schema.deepCopy(); base.remove(List.of("enum", "const"));
            for (JsonNode item : schema.get("enum")) validate(base, item, path, 0, new int[]{0});
        }
        if (schema.has("const")) {
            var base = (com.fasterxml.jackson.databind.node.ObjectNode) schema.deepCopy(); base.remove("const");
            validate(base, schema.get("const"), path, 0, new int[]{0});
        }
    }

    private static void bounds(JsonNode schema, String path, String min, String max, boolean natural) {
        for (String key : List.of(min, max)) if (schema.has(key)) {
            JsonNode n = schema.get(key);
            if (!n.isNumber() || !finite(n) || (natural && (!n.isIntegralNumber() || n.bigIntegerValue().signum() < 0)))
                fail(path, key + " 的数值无效");
        }
        if (schema.has(min) && schema.has(max) && schema.get(min).decimalValue().compareTo(schema.get(max).decimalValue()) > 0)
            fail(path, min + " 不能大于 " + max);
    }

    private static void validate(JsonNode schema, JsonNode value, String path, int depth, int[] nodes) {
        if (depth > 32 || ++nodes[0] > 16384) fail(path, "结果层级或节点过多");
        String type = schema.path("type").asText();
        if (value.isNumber() && !finite(value)) fail(path, "必须是有限 JSON 数值");
        boolean matches = switch (type) {
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "number" -> value.isNumber();
            case "integer" -> value.isNumber() && value.decimalValue().stripTrailingZeros().scale() <= 0;
            case "boolean" -> value.isBoolean();
            case "null" -> value.isNull();
            default -> false;
        };
        if (!matches) fail(path, "必须是 " + type);
        if (schema.has("const") && !equal(schema.get("const"), value)) fail(path, "不符合 const");
        if (schema.has("enum")) {
            boolean found = false;
            for (var item : schema.get("enum")) found |= equal(item, value);
            if (!found) fail(path, "不在 enum 范围内");
        }
        if (type.equals("object")) {
            for (var required : schema.path("required")) if (!value.has(required.asText())) fail(path, "缺少属性 " + required.asText());
            value.fields().forEachRemaining(entry -> {
                var child = schema.path("properties").get(entry.getKey());
                if (child != null) validate(child, entry.getValue(), path + "." + entry.getKey(), depth + 1, nodes);
                else {
                    if (!schema.path("additionalProperties").asBoolean(true)) fail(path, "不允许额外属性 " + entry.getKey());
                    countValue(entry.getValue(), path, depth + 1, nodes);
                }
            });
        } else if (type.equals("array")) {
            range(schema, value.size(), "minItems", "maxItems", path);
            for (int i = 0; i < value.size(); i++) validate(schema.get("items"), value.get(i), path + "[" + i + "]", depth + 1, nodes);
        } else if (type.equals("string")) {
            String text = value.textValue();
            range(schema, text.codePointCount(0, text.length()), "minLength", "maxLength", path);
        } else if (value.isNumber()) {
            if (schema.has("minimum") && value.decimalValue().compareTo(schema.get("minimum").decimalValue()) < 0) fail(path, "小于 minimum");
            if (schema.has("maximum") && value.decimalValue().compareTo(schema.get("maximum").decimalValue()) > 0) fail(path, "大于 maximum");
        }
    }

    private static void range(JsonNode schema, int size, String min, String max, String path) {
        if (schema.has(min) && java.math.BigDecimal.valueOf(size).compareTo(schema.get(min).decimalValue()) < 0) fail(path, "小于 " + min);
        if (schema.has(max) && java.math.BigDecimal.valueOf(size).compareTo(schema.get(max).decimalValue()) > 0) fail(path, "大于 " + max);
    }

    private static void countValue(JsonNode value, String path, int depth, int[] nodes) {
        if (depth > 32 || ++nodes[0] > 16384) fail(path, "结果层级或节点过多");
        for (var child : value) countValue(child, path, depth + 1, nodes);
    }

    private static boolean equal(JsonNode a, JsonNode b) {
        return a.equals((x, y) -> x.isNumber() && y.isNumber() ? x.decimalValue().compareTo(y.decimalValue()) : x.equals(y) ? 0 : 1, b);
    }

    private static boolean finite(JsonNode value) {
        return !(value.isDouble() || value.isFloat()) || Double.isFinite(value.doubleValue());
    }

    private static void fail(String path, String message) { throw new IllegalArgumentException(path + ": " + message); }
}
