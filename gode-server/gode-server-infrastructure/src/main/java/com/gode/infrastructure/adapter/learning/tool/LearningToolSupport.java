package com.gode.infrastructure.adapter.learning.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import java.util.*;

final class LearningToolSupport {
    private LearningToolSupport() {}
    static void arguments(JsonNode args, Set<String> allowed) {
        objectArguments(args, allowed);
        if (!args.path("action").isTextual()) throw new IllegalArgumentException("需要 action 参数");
    }
    static void objectArguments(JsonNode args, Set<String> allowed) {
        if (args == null || !args.isObject()) throw new IllegalArgumentException("工具参数必须是对象");
        args.fieldNames().forEachRemaining(key -> { if (!allowed.contains(key)) throw new IllegalArgumentException("不支持参数：" + key); });
    }
    static int offset(JsonNode args) {
        JsonNode value = args.path("offset");
        if (!value.isMissingNode() && (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0 || value.intValue() > 1000000))
            throw new IllegalArgumentException("分页参数错误");
        return value.asInt(0);
    }
    static ToolExecutionResult success(String value) { return ToolExecutionResult.success(List.of(new TextBlock(value))); }
    static ToolExecutionResult failure(String code, Throwable failure) {
        while (failure.getCause() != null) failure = failure.getCause();
        String message = failure instanceof IllegalArgumentException ? failure.getMessage()
                : failure instanceof java.util.concurrent.CancellationException ? "操作已取消；已发送的保存需核对原文，勿重复创建"
                : "学习工具执行失败或超时；保存结果未确认时请先核对，不要自动重试写入";
        return ToolExecutionResult.failure(code, message);
    }
}
