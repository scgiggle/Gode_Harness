package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.skill.*;
import java.util.Optional;

/** Skill 来源契约；发现只返回元数据，load 和 readResource 按需读取当前正文。 */
public interface ISkillProvider {
    String id();
    SkillCatalog list(CancellationToken cancellation);
    Optional<SkillDefinition> load(String name, CancellationToken cancellation);
    SkillDefinition readResource(String name, String relativePath, CancellationToken cancellation);
    default boolean removable() { return false; }
    default void remove(String name, CancellationToken cancellation) {
        throw new IllegalArgumentException("此来源的 Skill 不支持删除，可选择停用");
    }
}
