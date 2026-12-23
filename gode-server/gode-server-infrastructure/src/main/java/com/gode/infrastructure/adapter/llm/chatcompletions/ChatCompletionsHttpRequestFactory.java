package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.LlmConnectionOptions;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 构造 Chat Completions HTTP 请求，不负责发送。
 */
public final class ChatCompletionsHttpRequestFactory {

    private final LlmConnectionOptions connection;

    private final ChatCompletionsRequestEncoder requestEncoder;

    public ChatCompletionsHttpRequestFactory(
            LlmConnectionOptions connection,
            ChatCompletionsRequestEncoder requestEncoder
    ) {
        this.connection = Objects.requireNonNull(
                connection,
                "connection"
        );

        this.requestEncoder = Objects.requireNonNull(
                requestEncoder,
                "requestEncoder"
        );
    }

    public HttpRequest create(GenerateOptions request) {
        return create(request, com.gode.domain.agent.adapter.port.IRuntimeTelemetry.NONE);
    }

    public HttpRequest create(GenerateOptions request, com.gode.domain.agent.adapter.port.IRuntimeTelemetry.Operation observation) {
        Objects.requireNonNull(request, "request");

        // 内部请求对象 → 服务端需要的 JSON 字符串。
        var encoded = requestEncoder.encode(request);
        String body = encoded.toString();
        // 在认证头添加前捕获同一份编码正文；观察者不能改写已经生成的待发送字符串。
        try { observation.modelWireRequest(encoded); }
        catch (RuntimeException ignored) { /* 调试记录失败不能改变模型请求。 */ }

        // 每次创建独立 Builder，不在请求之间共享可变状态。
        return HttpRequest.newBuilder(connection.endpoint())
                .timeout(connection.responseHeadersTimeout())
                .header(
                        "Authorization",
                        "Bearer " + connection.apiKey()
                )
                .header(
                        "Content-Type",
                        "application/json"
                )
                .header(
                        "Accept",
                        "text/event-stream"
                )
                .POST(HttpRequest.BodyPublishers.ofString(
                        body,
                        StandardCharsets.UTF_8
                ))
                .build();
    }
}
