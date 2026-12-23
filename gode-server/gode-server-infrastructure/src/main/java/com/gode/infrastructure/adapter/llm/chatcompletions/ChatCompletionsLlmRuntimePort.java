package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.StreamChunk;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Supplier;

/**
 * 将 Loop 的模型调用接口接到 Chat Completions HTTP 实现。
 *
 * 不负责创建、关闭共享线程池，也不负责执行工具。
 */
public final class ChatCompletionsLlmRuntimePort implements ILlmRuntimePort {

    private final HttpClient httpClient;

    private final ChatCompletionsHttpRequestFactory requestFactory;

    /** 每次模型调用创建独立解码器，不能在调用之间共用其可变状态。 */
    private final Supplier<ChatCompletionsStreamDecoder> decoderFactory;

    private final ExecutorService ioExecutor;

    private final ScheduledExecutorService scheduler;

    private final Duration idleTimeout;

    public ChatCompletionsLlmRuntimePort(
            HttpClient httpClient,
            ChatCompletionsHttpRequestFactory requestFactory,
            Supplier<ChatCompletionsStreamDecoder> decoderFactory,
            ExecutorService ioExecutor,
            ScheduledExecutorService scheduler,
            Duration idleTimeout
    ) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");

        // 不让认证信息随自动重定向发往其他地址。
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "httpClient must not automatically follow redirects"
            );
        }

        this.requestFactory = Objects.requireNonNull(
                requestFactory, "requestFactory"
        );
        this.decoderFactory = Objects.requireNonNull(
                decoderFactory, "decoderFactory"
        );
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");

        Objects.requireNonNull(idleTimeout, "idleTimeout");
        if (idleTimeout.isZero() || idleTimeout.isNegative()) {
            throw new IllegalArgumentException("idleTimeout must be positive");
        }
        try {
            idleTimeout.toNanos();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("idleTimeout is too large", failure);
        }
        this.idleTimeout = idleTimeout;
    }

    @Override
    public Flow.Publisher<StreamChunk> stream(
            GenerateOptions request,
            CancellationToken cancellation
    ) {
        return stream(request, cancellation, IRuntimeTelemetry.NONE);
    }

    @Override public Flow.Publisher<StreamChunk> stream(GenerateOptions request, CancellationToken cancellation,
            IRuntimeTelemetry.Operation observation) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(cancellation, "cancellation");

        // 只构造请求，还没有发往模型服务。
        observation.modelRequest(request);
        HttpRequest httpRequest = requestFactory.create(request, observation);

        // 每次调用创建独立发布者；订阅者请求数据后才发送 HTTP 请求。
        return new ChatCompletionsHttpPublisher(
                httpClient,
                httpRequest,
                cancellation,
                decoderFactory,
                ioExecutor,
                scheduler,
                idleTimeout
        );
    }
}
