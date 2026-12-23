package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.llm.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** Chat Completions protocol provider; executor ownership remains with its plugin. */
public final class ChatCompletionsRuntimeFactory implements ILlmRuntimeFactory, AutoCloseable {
    private final ObjectMapper json;
    private final ExecutorService io;
    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean closed = new AtomicBoolean();

    public ChatCompletionsRuntimeFactory(ObjectMapper json, ExecutorService io, ScheduledExecutorService scheduler) {
        this.json = Objects.requireNonNull(json);
        this.io = Objects.requireNonNull(io);
        this.scheduler = Objects.requireNonNull(scheduler);
    }
    public String provider() { return "chatcompletions"; }
    private void ensureOpen() {
        if (closed.get()) throw new IllegalStateException("Model provider plugin is stopped");
    }
    public ILlmRuntimePort create(LlmRuntimeOptions options) {
        ensureOpen();
        var runtime = assemble(options.connection(), json, options.maxTokensField(), options.includeUsage(),
                options.replayReasoning(), options.assumeMissingCacheCountsAreZero(), io, scheduler);
        return new ILlmRuntimePort() {
            public java.util.concurrent.Flow.Publisher<StreamChunk> stream(GenerateOptions request, CancellationToken cancellation) {
                ensureOpen(); return runtime.stream(request, cancellation);
            }
            public java.util.concurrent.Flow.Publisher<StreamChunk> stream(GenerateOptions request, CancellationToken cancellation,
                    IRuntimeTelemetry.Operation observation) {
                ensureOpen(); return runtime.stream(request, cancellation, observation);
            }
        };
    }
    public void close() { closed.set(true); }

    private static ILlmRuntimePort assemble(
            LlmConnectionOptions connection,
            ObjectMapper objectMapper,
            String maxTokensField,
            boolean includeUsage,
            boolean replayReasoning,
            boolean assumeMissingCacheCountsAreZero,
            ExecutorService ioExecutor,
            ScheduledExecutorService scheduler
    ) {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(objectMapper, "objectMapper");
        Objects.requireNonNull(ioExecutor, "ioExecutor");
        Objects.requireNonNull(scheduler, "scheduler");

        // 1. 内部消息 → 服务端消息格式。
        ChatCompletionsMessageEncoder messageEncoder =
                new ChatCompletionsMessageEncoder(objectMapper, replayReasoning);

        // 2. GenerateOptions → 请求 JSON。
        ChatCompletionsRequestEncoder requestEncoder =
                new ChatCompletionsRequestEncoder(
                        objectMapper,
                        messageEncoder,
                        maxTokensField,
                        includeUsage
                );

        // 3. 请求 JSON + 连接配置 → HttpRequest。
        ChatCompletionsHttpRequestFactory requestFactory =
                new ChatCompletionsHttpRequestFactory(connection, requestEncoder);

        // 4. 创建可复用的 HTTP 客户端。
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connection.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        // 5. 每次请求创建独立的流式解码器。
        Supplier<ChatCompletionsStreamDecoder> decoderFactory =
                () -> new ChatCompletionsStreamDecoder(
                        objectMapper,
                        new ChatCompletionsUsageDecoder(assumeMissingCacheCountsAreZero),
                        new ChatCompletionsFinishReasonDecoder()
                );

        // 6. 将所有组件连接到领域接口。
        return new ChatCompletionsLlmRuntimePort(
                httpClient,
                requestFactory,
                decoderFactory,
                ioExecutor,
                scheduler,
                connection.idleTimeout()
        );
    }
    public List<String> models(LlmRuntimeOptions options) throws Exception {
        ensureOpen();
        String address = options.connection().endpoint().toString();
        URI uri = URI.create(address.substring(0, address.length() - "/chat/completions".length()) + "/models");
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + options.connection().apiKey()).header("Accept", "application/json").GET().build();
        var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        try {
            var response = pending.get(16, TimeUnit.SECONDS);
            try (InputStream body = response.body()) {
                var timeout = scheduler.schedule(() -> { try { body.close(); } catch (IOException ignored) {} }, 15, TimeUnit.SECONDS);
                try {
                    if (response.statusCode() != 200) throw new IllegalArgumentException(httpError(response.statusCode(), true));
                    byte[] bytes = body.readNBytes(2000001);
                    if (bytes.length > 2000000) throw new IllegalArgumentException("模型列表过大，请手动填写模型名");
                    JsonNode data = json.readTree(bytes);
                    if (data == null || !data.path("data").isArray()) throw new IllegalArgumentException("服务未返回兼容的模型列表，请手动填写模型名");
                    SortedSet<String> ids = new TreeSet<>();
                    for (JsonNode item : data.path("data")) {
                        String id = item.path("id").asText("");
                        if (!id.isBlank() && id.length() <= 200 && !id.chars().anyMatch(Character::isISOControl)) ids.add(id);
                        if (ids.size() >= 2000) break;
                    }
                    return List.copyOf(ids);
                } finally { timeout.cancel(false); }
            }
        } finally { pending.cancel(true); }
    }

    public String normalizeEndpoint(String input) {
        try {
            URI uri = URI.create(input.trim());
            if (!List.of("http", "https").contains(Objects.toString(uri.getScheme(), "").toLowerCase(Locale.ROOT))
                    || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalArgumentException();
            String address = uri.toString().replaceAll("/+$", "");
            if (uri.getPath().isEmpty() || uri.getPath().equals("/")) address += "/v1";
            if (!address.endsWith("/chat/completions")) address += "/chat/completions";
            return address;
        } catch (RuntimeException failure) { throw new IllegalArgumentException("请输入有效的 HTTP/HTTPS 模型地址，不包含查询参数或登录凭据"); }
    }
    private static String httpError(int status, boolean listing) {
        return switch (status) {
            case 401, 403 -> "认证失败（HTTP " + status + "），请检查 API Key 和访问权限";
            case 404 -> listing ? "服务不提供模型列表，请手动填写模型名后测试连接" : "聊天地址或模型不存在（HTTP 404）";
            case 400 -> "请求被拒绝（HTTP 400），请检查模型名称、输出参数和思考强度";
            case 429 -> "请求限流或额度不足（HTTP 429），请稍后重试";
            default -> "模型服务返回 HTTP " + status + "，请检查服务状态与配置";
        };
    }
}
