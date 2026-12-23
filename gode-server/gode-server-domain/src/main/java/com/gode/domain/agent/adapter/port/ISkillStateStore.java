package com.gode.domain.agent.adapter.port;

import java.util.Set;

/** 用户管理的停用名称，与 Skill 文件中的调用限制分开保存。 */
public interface ISkillStateStore {
    Set<String> disabledNames();
    void saveDisabledNames(Set<String> names);
}
