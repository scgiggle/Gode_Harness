package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionResult;
import com.gode.domain.agent.service.runtime.plugin.HarnessPlugin;
import com.gode.domain.agent.service.runtime.plugin.PluginContext;
import com.gode.domain.agent.service.runtime.tool.ToolExecutionListener;

/** 通过监听工具执行过程记录日志，不注册工具。 */
public final class ToolExecutionLogPlugin implements HarnessPlugin {

    private static final System.Logger LOG =
            System.getLogger(ToolExecutionLogPlugin.class.getName());

    @Override
    public String id() {
        return "tool-execution-log";
    }

    @Override
    public void apply(PluginContext context) {
        context.onToolExecution(new ToolExecutionListener() {

            @Override
            public void onStarted(
                    ToolCallBlock call,
                    ToolExecutionContext executionContext
            ) {
                LOG.log(
                        System.Logger.Level.INFO,
                        "[工具监听] 开始：{0}",
                        call.name()
                );
            }

            @Override
            public void onCompleted(
                    ToolCallBlock call,
                    ToolExecutionContext executionContext,
                    ToolExecutionResult result
            ) {
                LOG.log(
                        System.Logger.Level.INFO,
                        "[工具监听] 结束：{0}，状态：{1}",
                        call.name(),
                        result.isError() ? "业务失败" : "成功"
                );
            }

            @Override
            public void onFailed(
                    ToolCallBlock call,
                    ToolExecutionContext executionContext,
                    Throwable failure
            ) {
                // 不输出参数、返回内容或异常详情，避免泄露敏感数据。
                LOG.log(
                        System.Logger.Level.WARNING,
                        "[工具监听] 执行异常：{0}",
                        call.name()
                );
            }
        });
    }
}
