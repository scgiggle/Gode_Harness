package com.gode.infrastructure.adapter.learning.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.learning.adapter.port.ILearningAccountPort;
import com.gode.domain.learning.notes.adapter.port.ILeetcodeNotesPort;
import com.gode.domain.learning.mistake.service.MistakeBookService;

/** 学习工具的统一注册入口，沿用现有插件生命周期。 */
public record LearningToolsPlugin(MistakeBookService mistakes, ILearningAccountPort accounts,
        ILeetcodeNotesPort notes, ObjectMapper json, boolean readOnly) implements HarnessPlugin {
    public LearningToolsPlugin(MistakeBookService mistakes, ILearningAccountPort accounts,
            ILeetcodeNotesPort notes, ObjectMapper json) { this(mistakes, accounts, notes, json, false); }
    @Override public String id() { return "learning-tools"; }
    @Override public void apply(PluginContext context) {
        context.interceptTools(new LearningToolPolicy(accounts, readOnly));
        context.register(new LeetcodeNotesTool(notes, json));
        context.register(new MistakeBookTool(mistakes, accounts, json));
    }
}
