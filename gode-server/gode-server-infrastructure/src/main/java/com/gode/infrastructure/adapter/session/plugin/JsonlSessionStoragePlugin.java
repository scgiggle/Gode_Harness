package com.gode.infrastructure.adapter.session.plugin;

import com.gode.domain.agent.service.runtime.plugin.PluginContext;
import com.gode.domain.agent.service.runtime.plugin.capability.SessionStoragePlugin;
import com.gode.domain.agent.service.runtime.plugin.service.RuntimeServices;
import com.gode.infrastructure.adapter.session.JsonlSessionLogStore;
import java.nio.file.Path;
import java.util.Objects;

/** JSONL 实现及文件锁由插件持有，停用时关闭；消费方只使用 ISessionRepository。 */
public record JsonlSessionStoragePlugin(Path root) implements SessionStoragePlugin {
    public JsonlSessionStoragePlugin { Objects.requireNonNull(root); }
    public String id() { return "session-jsonl"; }
    public void apply(PluginContext context) {
        var repository = new JsonlSessionLogStore(root);
        context.onDispose(repository::close);
        context.provide(RuntimeServices.SESSIONS, repository);
        var children = new JsonlSessionLogStore(root.resolve("subagents"));
        context.onDispose(children::close);
        context.provide(RuntimeServices.CHILD_SESSIONS, children);
    }
}
