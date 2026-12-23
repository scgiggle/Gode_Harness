package com.gode.domain.agent.service.runtime.plugin.builtin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.ISkillProvider;
import com.gode.domain.agent.adapter.port.ISkillFileStore;
import com.gode.domain.agent.service.runtime.plugin.*;
import com.gode.domain.agent.service.runtime.skill.*;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import java.util.List;

/** 将来源、加载工具、资源读取和目录注入纳入同一个插件清理作用域。 */
public record SkillPlugin(SkillRegistry skills, List<ISkillProvider> providers,
        SessionRuntimeRegistry sessions, ObjectMapper json, ISkillFileStore files, int maxFileBytes) implements HarnessPlugin {
    /** 保留只读插件装配方式。 */
    public SkillPlugin(SkillRegistry skills, List<ISkillProvider> providers, SessionRuntimeRegistry sessions, ObjectMapper json) {
        this(skills, providers, sessions, json, null, 262144);
    }
    public SkillPlugin { providers = List.copyOf(providers); }
    public String id() { return "skills"; }
    public void apply(PluginContext context) {
        for (var provider : providers) context.onDispose(skills.register(provider));
        var loader = new LoadSkillTool(skills, json);
        context.register(loader);
        context.register(new ReadSkillResourceTool(skills, sessions, json));
        if (files != null) context.register(new WriteSkillTool(files, json, maxFileBytes));
        context.beforeModel(new SkillContextContributor(skills, () -> context.isRegistered(loader)));
    }
}
