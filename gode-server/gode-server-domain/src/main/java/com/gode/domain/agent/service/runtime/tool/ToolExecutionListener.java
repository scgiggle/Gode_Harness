package com.gode.domain.agent.service.runtime.tool;

import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;

/** 观察实际派发的工具调用，不负责权限判断或修改执行结果。 */
public interface ToolExecutionListener {

    /** 参数和可用性检查通过，即将调用具体工具。 */
    default void onStarted(
            ToolCallBlock call,
            ToolExecutionContext context
    ) {
    }

    /** 工具正常返回结果；结果本身可能表示业务失败。 */
    default void onCompleted(
            ToolCallBlock call,
            ToolExecutionContext context,
            ToolExecutionResult result
    ) {
    }

    /** 工具执行抛出异常，或异步执行异常结束。 */
    default void onFailed(
            ToolCallBlock call,
            ToolExecutionContext context,
            Throwable failure
    ) {
    }
}
