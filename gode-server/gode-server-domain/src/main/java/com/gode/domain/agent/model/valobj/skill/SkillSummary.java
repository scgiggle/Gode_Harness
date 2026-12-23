package com.gode.domain.agent.model.valobj.skill;

import java.util.Objects;

/** 目录只携带路由信息，不携带 Skill 正文。 */
public record SkillSummary(String name, String description, boolean modelInvocable,
        boolean userInvocable, String provider, boolean enabled, boolean deletable) {
    public SkillSummary(String name, String description, boolean modelInvocable, boolean userInvocable, String provider) {
        this(name, description, modelInvocable, userInvocable, provider, true, false);
    }
    public SkillSummary {
        if (!validName(name)) throw new IllegalArgumentException("Skill 名称必须是 1..64 字符的小写连字符名称");
        Objects.requireNonNull(description); Objects.requireNonNull(provider);
        description = description.replaceAll("\\s+", " ").trim();
        if (description.isEmpty() || description.length() > 4000 || provider.isBlank())
            throw new IllegalArgumentException("Skill 描述为空或过长");
    }

    public static boolean validName(String name) {
        return name != null && name.length() <= 64 && name.matches("[a-z0-9]+(?:-[a-z0-9]+)*");
    }
}
