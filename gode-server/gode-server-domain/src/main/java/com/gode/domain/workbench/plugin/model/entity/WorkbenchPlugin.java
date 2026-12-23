package com.gode.domain.workbench.plugin.model.entity;

import com.gode.domain.workbench.plugin.model.valobj.PluginBundle;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** 一个已安装的插件。修改源码或启停均产生新 revision，驱动客户端撤销旧实例。 */
public record WorkbenchPlugin(PluginBundle bundle, boolean enabled, String revision, String updatedAt) {
    public WorkbenchPlugin {
        Objects.requireNonNull(bundle, "bundle");
        UUID.fromString(revision);
        Instant.parse(updatedAt);
    }

    public static WorkbenchPlugin install(PluginBundle bundle) {
        return new WorkbenchPlugin(bundle, true, UUID.randomUUID().toString(), Instant.now().toString());
    }

    public WorkbenchPlugin withEnabled(boolean enabled) {
        return enabled == this.enabled ? this : new WorkbenchPlugin(bundle, enabled,
                UUID.randomUUID().toString(), Instant.now().toString());
    }
}
