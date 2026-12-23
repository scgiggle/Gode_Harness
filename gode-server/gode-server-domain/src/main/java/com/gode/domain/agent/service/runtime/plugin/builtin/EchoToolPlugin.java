package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.plugin.HarnessPlugin;
import com.gode.domain.agent.service.runtime.plugin.PluginContext;
import com.gode.domain.agent.service.runtime.tool.builtin.EchoTool;
import com.gode.domain.agent.service.runtime.tool.builtin.UppercaseTool;

import java.util.Objects;

/**
 * 提供 echo 和 uppercase 两个工具的示例插件。
 */
public final class EchoToolPlugin implements HarnessPlugin {

    private static final System.Logger LOG =
            System.getLogger(EchoToolPlugin.class.getName());

    private final ObjectMapper objectMapper;

    public EchoToolPlugin(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(
                objectMapper,
                "objectMapper"
        );
    }

    @Override
    public String id() {
        return "tool-echo";
    }

    @Override
    public void apply(PluginContext context) {
        context.effect(() -> {
            LOG.log(
                    System.Logger.Level.INFO,
                    "EchoToolPlugin 开始装配"
            );

            // 返回清理动作，逆序清理时这条日志最后执行。
            return () -> LOG.log(
                    System.Logger.Level.INFO,
                    "EchoToolPlugin 清理回调已执行"
            );
        });

        context.register(new EchoTool(objectMapper));
        context.register(new UppercaseTool(objectMapper));
    }
}
