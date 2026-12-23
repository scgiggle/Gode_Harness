package com.gode.infrastructure.adapter.telemetry.modelcall;

import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/** 本地诊断副本，独立于会话恢复与 OTel 正文上传。 */
public record ModelCallRecordSettings(boolean enabled, Path directory, int maxBytes,
        int retentionDays, int maxFiles, int queueCapacity) {
    public ModelCallRecordSettings {
        directory = Objects.requireNonNull(directory).toAbsolutePath().normalize();
        if (maxBytes < 16384 || maxBytes > 4194304 || retentionDays < 1 || retentionDays > 365
                || maxFiles < 1 || maxFiles > 10000 || queueCapacity < 1 || queueCapacity > 128)
            throw new IllegalArgumentException("Invalid model call record limits");
    }
    public static ModelCallRecordSettings fromEnvironment(Map<String, String> env, Path directory) {
        String value = env.getOrDefault("GODE_MODEL_RECORDING_ENABLED", "true");
        if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false"))
            throw new IllegalArgumentException("GODE_MODEL_RECORDING_ENABLED must be true or false");
        if (!Boolean.parseBoolean(value)) return disabled(directory);
        return new ModelCallRecordSettings(true, directory,
                number(env, "GODE_MODEL_RECORDING_MAX_BYTES", 262144),
                number(env, "GODE_MODEL_RECORDING_RETENTION_DAYS", 7),
                number(env, "GODE_MODEL_RECORDING_MAX_FILES", 1000),
                number(env, "GODE_MODEL_RECORDING_QUEUE_CAPACITY", 32));
    }
    public static ModelCallRecordSettings disabled(Path directory) {
        return new ModelCallRecordSettings(false, directory, 262144, 7, 1000, 32);
    }
    private static int number(Map<String, String> env, String name, int fallback) {
        try { return Integer.parseInt(env.getOrDefault(name, Integer.toString(fallback))); }
        catch (NumberFormatException invalid) { throw new IllegalArgumentException(name + " must be an integer"); }
    }
}
