package com.gode.domain.agent.model.valobj.skill;

import java.util.Locale;

/** 写入只能指向指定 Skill 包内的普通相对文件，兼容 Windows 文件名规则。 */
public final class SkillFilePath {
    private SkillFilePath() {}

    public static void validate(String name, String path) {
        if (!SkillSummary.validName(name) || name.toUpperCase(Locale.ROOT).matches("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]"))
            throw new IllegalArgumentException("Skill name 无效或是系统保留名称");
        if (path == null || path.length() > 500 || path.isBlank()) throw new IllegalArgumentException("需要相对文件路径");
        String[] parts = path.split("/", -1);
        if (parts.length > 12) throw new IllegalArgumentException("资源目录层级过深");
        for (String part : parts) {
            String stem = part.split("\\.", 2)[0].toUpperCase(Locale.ROOT);
            if (!part.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,119}") || part.endsWith(".")
                    || stem.matches("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]")
                    || (part.equalsIgnoreCase("SKILL.md") && !path.equals("SKILL.md")))
                throw new IllegalArgumentException("只允许包内普通相对路径，主文件必须准确写为 SKILL.md");
        }
    }
}
