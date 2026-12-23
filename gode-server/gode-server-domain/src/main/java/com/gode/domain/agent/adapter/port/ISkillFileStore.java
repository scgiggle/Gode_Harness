package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.skill.SkillFileSnapshot;

/** 本地 Skill 原文读写边界；保存必须比较读取时的版本，不能无条件覆盖。 */
public interface ISkillFileStore {
    SkillFileSnapshot read(String name, String path, CancellationToken cancellation);
    SkillFileSnapshot save(String name, String path, String content, String baseVersion, CancellationToken cancellation);
}
