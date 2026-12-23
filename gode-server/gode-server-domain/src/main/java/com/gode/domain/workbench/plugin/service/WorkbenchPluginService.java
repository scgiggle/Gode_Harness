package com.gode.domain.workbench.plugin.service;

import com.gode.domain.workbench.plugin.adapter.repository.IWorkbenchPluginRepository;
import com.gode.domain.workbench.plugin.model.entity.WorkbenchPlugin;
import com.gode.domain.workbench.plugin.model.valobj.PluginBundle;
import java.util.*;

/** 安装、替换、启停与运行反馈的领域服务；不执行模型生成的服务端代码。 */
public final class WorkbenchPluginService {
    public record RuntimeStatus(String revision, String status, String error) {}
    public record PluginSummary(String id, String title, String description, String icon, String slot, int height,
            boolean enabled, String revision, String updatedAt, RuntimeStatus runtime) {}
    private final IWorkbenchPluginRepository repository;
    private final Map<String, RuntimeStatus> runtime = new HashMap<>();

    public WorkbenchPluginService(IWorkbenchPluginRepository repository) {
        this.repository = Objects.requireNonNull(repository);
    }

    public synchronized List<PluginSummary> list() {
        return repository.findAll().stream().map(this::summary).toList();
    }

    public synchronized WorkbenchPlugin get(String id) {
        PluginBundle.requireId(id);
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("插件不存在：" + id));
    }

    public synchronized PluginSummary install(PluginBundle bundle) {
        if (repository.findById(bundle.id()).isEmpty() && repository.findAll().size() >= 32)
            throw new IllegalArgumentException("最多安装 32 个界面插件，请先删除不再使用的插件");
        var plugin = WorkbenchPlugin.install(bundle);
        repository.save(plugin);
        runtime.remove(bundle.id());
        return summary(plugin);
    }

    public synchronized PluginSummary setEnabled(String id, boolean enabled) {
        var old = get(id);
        var plugin = old.withEnabled(enabled);
        repository.save(plugin);
        if (!old.revision().equals(plugin.revision())) runtime.remove(id);
        return summary(plugin);
    }

    public synchronized void remove(String id) {
        PluginBundle.requireId(id);
        repository.delete(id);
        runtime.remove(id);
    }

    /** 旧实例的延迟上报不能覆盖新版本；运行状态只在本进程中保存。 */
    public synchronized void report(String id, String revision, String status, String error) {
        var plugin = get(id);
        if (!plugin.enabled() || !plugin.revision().equals(revision)) return;
        if (!Set.of("active", "failed", "waiting-client").contains(status)) throw new IllegalArgumentException("无效运行状态");
        String detail = Objects.requireNonNullElse(error, "");
        runtime.put(id, new RuntimeStatus(revision, status, detail.substring(0, Math.min(1000, detail.length()))));
    }

    private PluginSummary summary(WorkbenchPlugin plugin) {
        var b = plugin.bundle();
        return new PluginSummary(b.id(), b.title(), b.description(), b.icon(), b.slot(), b.height(), plugin.enabled(),
                plugin.revision(), plugin.updatedAt(), runtime.getOrDefault(b.id(),
                new RuntimeStatus(plugin.revision(), plugin.enabled() ? "waiting-client" : "disabled", "")));
    }
}
