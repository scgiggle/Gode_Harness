package com.gode.domain.agent.model.valobj.skill;

import java.util.List;

/** complete=false 表示发现失败或目录限额截断，不能把未列出的条目推断为不存在。 */
public record SkillCatalog(List<SkillSummary> skills, boolean complete) {
    public SkillCatalog { skills = List.copyOf(skills); }
}
