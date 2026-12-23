package com.gode.domain.workbench.plugin.adapter.repository;

import com.gode.domain.workbench.plugin.model.entity.WorkbenchPlugin;
import java.util.List;
import java.util.Optional;

/** 插件包的持久化边界，领域层不依赖本地路径或 JSON 文件。 */
public interface IWorkbenchPluginRepository {
    List<WorkbenchPlugin> findAll();
    Optional<WorkbenchPlugin> findById(String id);
    void save(WorkbenchPlugin plugin);
    void delete(String id);
}
