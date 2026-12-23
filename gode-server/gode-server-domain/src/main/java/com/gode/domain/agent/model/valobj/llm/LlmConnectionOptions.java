package com.gode.domain.agent.model.valobj.llm;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * HTTP 模型连接配置，具体协议由模型提供方实现。
 *
 * endpoint 使用提供方规范化后的完整请求地址，本值对象不拼接路径。
 * Key 来自可信的后端配置，不放进模型消息。
 *
 * 此类只保存配置，具体超时机制由后续 HTTP 实现负责。
 */
public record LlmConnectionOptions(
        URI endpoint,
        String apiKey,
        Duration connectTimeout,
        Duration responseHeadersTimeout,
        Duration idleTimeout
) {

    public LlmConnectionOptions {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(apiKey, "apiKey");

        String scheme = endpoint.getScheme();

        if (!"http".equalsIgnoreCase(scheme)
                && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException(
                    "endpoint must use HTTP or HTTPS"
            );
        }

        if (endpoint.getHost() == null) {
            throw new IllegalArgumentException(
                    "endpoint must contain a valid host"
            );
        }

        int port = endpoint.getPort();

        if (port != -1 && (port < 1 || port > 65535)) {
            throw new IllegalArgumentException(
                    "endpoint port must be between 1 and 65535"
            );
        }

        // 当前使用请求头认证，不支持 URL 内嵌凭据或查询参数。
        if (endpoint.getRawUserInfo() != null
                || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null) {
            throw new IllegalArgumentException(
                    "endpoint must not contain credentials, query or fragment"
            );
        }

        String path = endpoint.getRawPath();

        if (path == null || path.isEmpty() || "/".equals(path)) {
            throw new IllegalArgumentException(
                    "endpoint must contain the complete request path"
            );
        }

        // Key 应是原始令牌，不包含 Bearer 前缀。
        // 同时拒绝换行等不适合放入 HTTP 请求头的字符。
        if (apiKey.isBlank()
                || apiKey.chars().anyMatch(c -> c <= 0x20 || c >= 0x7f)) {
            throw new IllegalArgumentException(
                    "apiKey must be a non-empty printable ASCII token"
            );
        }

        requirePositive(connectTimeout, "connectTimeout");
        requirePositive(responseHeadersTimeout, "responseHeadersTimeout");
        requirePositive(idleTimeout, "idleTimeout");
    }

    private static void requirePositive(
            Duration value,
            String name
    ) {
        Objects.requireNonNull(value, name);

        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(
                    name + " must be positive"
            );
        }
    }

    /**
     * record 默认的 toString 会输出所有字段，
     * 因此必须覆盖，避免直接打印出 API Key。
     */
    @Override
    public String toString() {
        return "LlmConnectionOptions["
                + "endpoint=" + endpoint
                + ", apiKey=***"
                + ", connectTimeout=" + connectTimeout
                + ", responseHeadersTimeout=" + responseHeadersTimeout
                + ", idleTimeout=" + idleTimeout
                + "]";
    }
}
