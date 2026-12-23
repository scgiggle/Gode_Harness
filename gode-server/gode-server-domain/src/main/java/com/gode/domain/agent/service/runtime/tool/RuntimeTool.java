package com.gode.domain.agent.service.runtime.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;

import java.util.concurrent.CompletionStage;

/**
 * 一个可以被工具运行层管理的具体工具。
 */
public interface RuntimeTool {

    /**
     * 提供给模型的工具定义。
     * 注册期间，工具名称和定义应保持稳定。
     */
    ToolSchema schema();

    /**
     * 当前上下文是否允许使用这个工具。
     * 工具列表展示时检查一次，真正执行前还需要重新检查。
     */
    boolean isAvailable(ToolExecutionContext context);

    /**
     * 检查解析后的工具参数。
     *
     * 参数不合法时抛出 IllegalArgumentException。
     * 实现方应检查必填字段、类型及业务约束，不能仅依赖模型遵守 JSON Schema。
     */
    void validateArguments(JsonNode arguments);

    /** 合作式执行预算，0 表示不设期限；仅运行层读取，不发送给模型。
     * 声明预算的工具必须转发取消信号，并在自身工作结算后完成结果。 */
    default long timeoutMs(JsonNode arguments) { return 0; }

    /** 必须明确声明本次调用可并发；默认独占，不向模型公开。
     * 分类和 validateArguments 必须无副作用，调度会在启动前重复检查，参数均为独立副本。
     * true 同时要求执行体及其共享依赖可安全地与其他已准入的并发调用重叠。 */
    default boolean isConcurrencySafe(JsonNode arguments) { return false; }

    /**
     * 执行经过检查的工具调用。
     *
     * 普通业务失败返回错误结果。
     * 实现方需要响应取消，并在操作结束或明确结算后完成结果。
     */
    CompletionStage<ToolExecutionResult> execute(
            String callId,
            JsonNode arguments,
            ToolExecutionContext context,
            CancellationToken cancellation
    );
}
