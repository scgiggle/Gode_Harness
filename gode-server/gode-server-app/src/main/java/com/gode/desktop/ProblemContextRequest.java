package com.gode.desktop;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.model.valobj.context.ProblemContextInput;
import java.util.Set;

/** 桌面请求校验；哈希由领域层计算，不信任客户端传来的版本号。 */
final class ProblemContextRequest {
    private ProblemContextRequest() {}
    static ProblemContextInput read(JsonNode body) {
        if (!body.has("problemContext")) return null; // 兼容旧客户端 context 字符串。
        if (!body.path("context").asText("").isBlank()) throw new IllegalArgumentException("不能同时提交两种题目上下文");
        JsonNode value = body.get("problemContext");
        object(value, Set.of("problem", "includeCode", "code"));
        if (!value.has("problem") || !value.has("code") || !value.path("includeCode").isBoolean())
            throw new IllegalArgumentException("题目上下文格式无效");
        ProblemContextInput.Problem problem = null;
        if (!value.get("problem").isNull()) {
            var p = value.get("problem"); object(p, Set.of("slug", "text"));
            problem = new ProblemContextInput.Problem(text(p, "slug", 200), text(p, "text", 180000));
        }
        ProblemContextInput.Code code = null;
        if (!value.get("code").isNull()) {
            var c = value.get("code"); object(c, Set.of("language", "text"));
            code = new ProblemContextInput.Code(text(c, "language", 50), text(c, "text", 180000));
        }
        return new ProblemContextInput(problem, value.get("includeCode").booleanValue(), code);
    }
    private static String text(JsonNode object, String name, int max) {
        var value = object.get(name);
        if (value == null || !value.isTextual() || value.textValue().length() > max)
            throw new IllegalArgumentException("题目上下文字段无效：" + name);
        return value.textValue();
    }
    private static void object(JsonNode value, Set<String> fields) {
        if (value == null || !value.isObject()) throw new IllegalArgumentException("题目上下文需要对象");
        value.fieldNames().forEachRemaining(key -> {
            if (!fields.contains(key)) throw new IllegalArgumentException("题目上下文包含未知字段");
        });
    }
}
