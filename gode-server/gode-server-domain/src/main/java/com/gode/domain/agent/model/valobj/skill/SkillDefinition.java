package com.gode.domain.agent.model.valobj.skill;

import java.util.Objects;

/** 只有被选中的 Skill 才加载正文。 */
public record SkillDefinition(SkillSummary summary, String content) {
    public SkillDefinition { Objects.requireNonNull(summary); Objects.requireNonNull(content); }
}
