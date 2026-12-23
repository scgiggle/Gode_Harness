package com.gode.desktop;

import java.nio.file.Path;
import java.util.Map;

/** Skill 路径及资源预算由应用配置，不由模型参数控制。 */
public record SkillSettings(Path root, int maxEntries, int maxFileBytes) {
    public static SkillSettings fromEnvironment(Map<String, String> env) {
        return new SkillSettings(WorkbenchPaths.dataDirectory(env, "GODE_SKILL_ROOT", "skills"),
                number(env, "GODE_SKILL_MAX_ENTRIES", 128, 1, 1024),
                number(env, "GODE_SKILL_MAX_FILE_BYTES", 262144, 1024, 4194304));
    }
    private static int number(Map<String, String> env, String name, int fallback, int min, int max) {
        try {
            int value = Integer.parseInt(env.getOrDefault(name, Integer.toString(fallback)));
            if (value < min || value > max) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException invalid) { throw new IllegalArgumentException(name + " 必须为 " + min + ".." + max + " 的整数"); }
    }
}
