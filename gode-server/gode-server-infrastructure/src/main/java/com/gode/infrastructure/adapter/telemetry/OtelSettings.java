package com.gode.infrastructure.adapter.telemetry;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/** 使用 OTLP/HTTP protobuf。未启用时不创建 SDK、线程或网络连接。 */
public record OtelSettings(boolean enabled, String serviceName, String tracesEndpoint,
        String metricsEndpoint, Duration metricInterval, double sampleRatio) {
    public OtelSettings {
        if (serviceName == null || serviceName.isBlank() || serviceName.length() > 128)
            throw new IllegalArgumentException("OTEL_SERVICE_NAME must contain 1..128 characters");
        validateEndpoint(tracesEndpoint); validateEndpoint(metricsEndpoint);
        if (metricInterval == null || metricInterval.toMillis() < 1000 || metricInterval.toMillis() > 3600000)
            throw new IllegalArgumentException("OTEL_METRIC_EXPORT_INTERVAL must be 1000..3600000 milliseconds");
        if (!Double.isFinite(sampleRatio) || sampleRatio < 0 || sampleRatio > 1)
            throw new IllegalArgumentException("GODE_OTEL_TRACE_SAMPLE_RATIO must be 0..1");
    }
    public static OtelSettings fromEnvironment(Map<String, String> env) {
        String flag = env.getOrDefault("GODE_OTEL_ENABLED", "false");
        if (!flag.equalsIgnoreCase("true") && !flag.equalsIgnoreCase("false"))
            throw new IllegalArgumentException("GODE_OTEL_ENABLED must be true or false");
        if (!Boolean.parseBoolean(flag)) return new OtelSettings(false, "gode-harness",
                "http://127.0.0.1:4318/v1/traces", "http://127.0.0.1:4318/v1/metrics", Duration.ofSeconds(30), 1);
        String endpoint = env.getOrDefault("OTEL_EXPORTER_OTLP_ENDPOINT", "http://127.0.0.1:4318").replaceAll("/+$", "");
        long interval;
        double ratio;
        try {
            interval = Long.parseLong(env.getOrDefault("OTEL_METRIC_EXPORT_INTERVAL", "30000"));
            ratio = Double.parseDouble(env.getOrDefault("GODE_OTEL_TRACE_SAMPLE_RATIO", "1"));
        } catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid OTel interval or sample ratio"); }
        return new OtelSettings(true, env.getOrDefault("OTEL_SERVICE_NAME", "gode-harness"),
                env.getOrDefault("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", endpoint + "/v1/traces"),
                env.getOrDefault("OTEL_EXPORTER_OTLP_METRICS_ENDPOINT", endpoint + "/v1/metrics"),
                Duration.ofMillis(interval), ratio);
    }
    private static void validateEndpoint(String value) {
        try {
            URI uri = URI.create(value);
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalArgumentException();
        } catch (RuntimeException failure) { throw new IllegalArgumentException("OTel endpoint must be HTTP/HTTPS without credentials or query parameters"); }
    }
}
