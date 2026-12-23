package com.gode.domain.agent.model.valobj.skill;

/** 本地文件原文及乐观锁版本；missing 只表示目标文件不存在。 */
public record SkillFileSnapshot(boolean exists, String content, String version) {
    public static SkillFileSnapshot missing() { return new SkillFileSnapshot(false, "", "missing"); }
}
