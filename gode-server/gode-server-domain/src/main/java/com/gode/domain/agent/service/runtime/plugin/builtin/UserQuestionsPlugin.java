package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.IUserQuestionPort;
import com.gode.domain.agent.service.runtime.interaction.AskUserQuestionTool;
import com.gode.domain.agent.service.runtime.plugin.*;

/** 交互式提问工具与审批分离，使用现有工具流水线和插件生命周期。 */
public record UserQuestionsPlugin(IUserQuestionPort questions, ObjectMapper json) implements HarnessPlugin {
    public String id() { return "user-questions"; }
    public void apply(PluginContext context) { context.register(new AskUserQuestionTool(questions, json)); }
}
