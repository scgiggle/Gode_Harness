package com.gode.infrastructure.adapter.learning.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.learning.recommend.service.PracticeRecommendationService;
import com.gode.domain.learning.recommend.adapter.port.IPracticeProgressPort;

/** 推荐能力沿用工具插件生命周期，停止时自动撤销注册。 */
public final class LearningPracticePlugin implements HarnessPlugin {
    private final PracticeRecommendationTool tool;
    public LearningPracticePlugin(PracticeRecommendationService service, IPracticeProgressPort progress, ObjectMapper json) {
        tool = new PracticeRecommendationTool(service, progress, json);
    }
    public String id() { return "learning-practice"; }
    public void apply(PluginContext context) { context.register(tool); }
}
