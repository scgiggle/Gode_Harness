package com.gode.domain.agent.service.runtime.plugin;

import java.util.List;

/** 从应用已装配的提供方中选择唯一实例；未知或重复 ID 明确失败。 */
public final class PluginSelection {
    private PluginSelection() {}
    public static <T extends HarnessPlugin> T select(List<T> candidates, String id) {
        var selected = candidates.stream().filter(plugin -> plugin.id().equals(id)).toList();
        if (selected.size() != 1) throw new IllegalArgumentException("Select exactly one plugin for: " + id);
        return selected.get(0);
    }
}
