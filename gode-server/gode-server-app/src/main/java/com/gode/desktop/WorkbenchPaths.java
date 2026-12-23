package com.gode.desktop;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/** 桌面和后端共用数据根目录；单项路径配置仍可用于开发隔离。 */
public final class WorkbenchPaths {
    private WorkbenchPaths() {}

    public static Path dataRoot(Map<String, String> env) {
        String configured = env.get("GODE_DATA_DIR");
        if (configured != null && !configured.isBlank()) return absolute(configured);

        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return absolute("D:/Gode Harness");
        if (os.contains("mac"))
            return Path.of(System.getProperty("user.home"), "Library", "Application Support", "Gode Harness");
        return Path.of(env.getOrDefault("XDG_CONFIG_HOME", System.getProperty("user.home") + "/.config"))
                .resolve("Gode Harness").toAbsolutePath().normalize();
    }

    public static Path dataDirectory(Map<String, String> env, String variable, String name) {
        String configured = env.get(variable);
        return configured != null && !configured.isBlank()
                ? absolute(configured) : dataRoot(env).resolve(name);
    }

    public static Path connectionFile(Map<String, String> env) {
        String configured = env.get("GODE_BACKEND_CONNECTION_FILE");
        return configured != null && !configured.isBlank()
                ? absolute(configured) : dataRoot(env).resolve("backend-connection.json");
    }

    private static Path absolute(String path) {
        return Path.of(path).toAbsolutePath().normalize();
    }
}
