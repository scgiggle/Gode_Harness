package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.FinishReason;
import com.gode.domain.agent.model.valobj.llm.LlmFailure;
import com.gode.domain.agent.model.valobj.llm.StreamChunk;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Flow;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 一次模型调用的 HTTP 流式发布者。
 *
 * 单次订阅、首次正数需求后发送；按需求投递分片，不自动重试。
 *
 * HttpClient、线程池和调度器由外部共享管理，
 * 单次请求结束不能关闭这些共享资源。
 */
public final class ChatCompletionsHttpPublisher implements Flow.Publisher<StreamChunk> {

    /** 限制单行和单个 SSE 事件，避免服务端无界积累一个事件。 */
    private static final int MAX_FRAME_CHARS = 1024 * 1024;

    private static final ChatCompletionsErrorDecoder ERROR_DECODER =
            new ChatCompletionsErrorDecoder();

    /** 真正发送请求的 HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 已组装好的请求，包含地址、认证头和 JSON 请求体。 */
    private final HttpRequest request;

    /** 外部发来的取消信号。 */
    private final CancellationToken cancellation;

    /** 开始处理响应时，创建本次调用独立的解码器。 */
    private final Supplier<ChatCompletionsStreamDecoder> decoderFactory;

    /** 执行响应体读取等可能阻塞的工作。 */
    private final ExecutorService ioExecutor;

    /** 调度空闲超时检查，不能和阻塞读取共用同一个工作线程。 */
    private final ScheduledExecutorService scheduler;

    /** 连续多久没有收到服务端数据，视为连接卡住。 */
    private final Duration idleTimeout;

    /**
     * 一个发布者只允许订阅一次。
     * 避免同一个调用被意外重复发送、产生重复费用。
     */
    private final AtomicBoolean subscribed = new AtomicBoolean();

    public ChatCompletionsHttpPublisher(
            HttpClient httpClient,
            HttpRequest request,
            CancellationToken cancellation,
            Supplier<ChatCompletionsStreamDecoder> decoderFactory,
            ExecutorService ioExecutor,
            ScheduledExecutorService scheduler,
            Duration idleTimeout
    ) {
        this.httpClient = Objects.requireNonNull(
                httpClient,
                "httpClient"
        );

        // 不让认证信息随自动重定向发往其他地址。
        if (httpClient.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "httpClient must not automatically follow redirects"
            );
        }

        this.request = Objects.requireNonNull(
                request,
                "request"
        );

        this.cancellation = Objects.requireNonNull(
                cancellation,
                "cancellation"
        );

        this.decoderFactory = Objects.requireNonNull(
                decoderFactory,
                "decoderFactory"
        );

        this.ioExecutor = Objects.requireNonNull(
                ioExecutor,
                "ioExecutor"
        );

        this.scheduler = Objects.requireNonNull(
                scheduler,
                "scheduler"
        );

        Objects.requireNonNull(idleTimeout, "idleTimeout");

        if (idleTimeout.isZero() || idleTimeout.isNegative()) {
            throw new IllegalArgumentException(
                    "idleTimeout must be positive"
            );
        }

        try {
            idleTimeout.toNanos();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException("idleTimeout is too large", failure);
        }

        this.idleTimeout = idleTimeout;
    }

    @Override
    public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
        Objects.requireNonNull(subscriber, "subscriber");

        if (!subscribed.compareAndSet(false, true)) {
            rejectSubscriber(subscriber);
            return;
        }

        Exchange exchange = new Exchange(subscriber);
        try {
            subscriber.onSubscribe(exchange);
        } catch (RuntimeException | Error failure) {
            exchange.cancel();
            return;
        }
        // onSubscribe 内允许重入 request/cancel，但不能提前启动其他信号。
        exchange.activate();
    }

    private static void rejectSubscriber(Flow.Subscriber<? super StreamChunk> subscriber) {
        AtomicBoolean cancelled = new AtomicBoolean();
        try {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long n) {
                    // 不启动第二次 HTTP 请求。
                }

                @Override
                public void cancel() {
                    cancelled.set(true);
                }
            });
            if (!cancelled.get()) {
                subscriber.onError(new IllegalStateException(
                        "This publisher supports only one subscriber"
                ));
            }
        } catch (RuntimeException | Error ignored) {
            // 不向已经抛出异常的订阅者继续回调。
        }
    }

    /** 一个工作线程处理数据；取消和看门狗只改变状态、解除阻塞。 */
    private final class Exchange implements Flow.Subscription, Runnable {

        private final Flow.Subscriber<? super StreamChunk> subscriber;
        private final Object lock = new Object();
        /** 串行化回调，并使 cancel 返回后不会开始新的回调。 */
        private final Object signalLock = new Object();

        private long demand;
        private boolean ready;
        private boolean workerStarted;
        private boolean cancelled;
        private boolean done;
        private boolean finishDelivered;
        private boolean resourcesClosed;
        private Throwable protocolFailure;
        private FinishReason stopReason;

        private CancellationToken.Registration registration;
        private CompletableFuture<HttpResponse<InputStream>> responseFuture;
        private InputStream responseBody;
        private ScheduledFuture<?> watchdog;
        private boolean readingNetwork;
        private long readStartedAt;

        private Exchange(Flow.Subscriber<? super StreamChunk> subscriber) {
            this.subscriber = subscriber;
        }

        private void activate() {
            synchronized (lock) {
                if (cancelled) {
                    return;
                }
            }

            try {
                CancellationToken.Registration installed = Objects.requireNonNull(
                        cancellation.onCancel(this::abort), "cancellation registration"
                );
                boolean close;
                synchronized (lock) {
                    close = cancelled || resourcesClosed;
                    if (!close) {
                        registration = installed;
                    }
                }
                if (close) {
                    closeRegistration(installed);
                }
            } catch (RuntimeException failure) {
                failProtocol(failure);
            }

            synchronized (lock) {
                ready = true;
            }
            startIfNeeded();
        }

        @Override
        public void request(long n) {
            synchronized (lock) {
                if (cancelled || done || finishDelivered) {
                    return;
                }
            }

            if (n <= 0) {
                failProtocol(new IllegalArgumentException("Demand must be positive"));
                startIfNeeded();
                return;
            }

            synchronized (lock) {
                // 饱和加法，防止 Long.MAX_VALUE + n 溢出为负数。
                demand = demand > Long.MAX_VALUE - n ? Long.MAX_VALUE : demand + n;
                lock.notifyAll();
            }
            startIfNeeded();
        }

        @Override
        public void cancel() {
            synchronized (signalLock) {
                synchronized (lock) {
                    if (cancelled || done) {
                        return;
                    }
                    cancelled = true;
                    lock.notifyAll();
                }
            }
            cleanup();
        }

        private void abort() {
            stop(new FinishReason.Aborted(new LlmFailure(
                    "CANCELLED", "Model call was cancelled"
            )));
        }

        private void stop(FinishReason reason) {
            synchronized (lock) {
                if (cancelled || done || finishDelivered || stopReason != null) {
                    return;
                }
                stopReason = reason;
                lock.notifyAll();
            }
            cleanup();
        }

        private void failProtocol(Throwable failure) {
            synchronized (lock) {
                if (cancelled || done || finishDelivered || protocolFailure != null) {
                    return;
                }
                protocolFailure = failure;
                lock.notifyAll();
            }
            cleanup();
        }

        private void startIfNeeded() {
            synchronized (lock) {
                if (!ready || workerStarted || cancelled || done
                        || (demand == 0 && protocolFailure == null)) {
                    return;
                }
                workerStarted = true;
            }
            try {
                ioExecutor.execute(this);
            } catch (RejectedExecutionException failure) {
                cleanup();
                signalError(failure);
            }
        }

        @Override
        public void run() {
            Throwable failure = null;
            try {
                checkActive();
                readResponse();
            } catch (Exception error) {
                failure = unwrap(error);
            } finally {
                cleanup();
            }

            Throwable invalid;
            FinishReason stopped;
            synchronized (lock) {
                if (cancelled || done) {
                    return;
                }
                invalid = protocolFailure;
                stopped = stopReason;
            }

            if (invalid != null) {
                signalError(invalid);
            } else if (stopped != null) {
                finishWith(stopped);
            } else if (failure == null) {
                signalComplete();
            } else if (failure instanceof InterruptedException) {
                signalError(failure);
                Thread.currentThread().interrupt();
            } else if (failure instanceof ProviderFailure provider) {
                finishWith(new FinishReason.Error(provider.failure));
            } else if (failure instanceof HttpTimeoutException) {
                finishWith(error("HTTP_TIMEOUT", "Timed out waiting for the model response"));
            } else if (failure instanceof CharacterCodingException
                    || failure instanceof IllegalArgumentException) {
                finishWith(error("MALFORMED_RESPONSE", "Model endpoint returned an invalid stream"));
            } else if (failure instanceof IOException || failure instanceof CancellationException) {
                finishWith(error("CONNECTION_ERROR", "Model connection failed or ended unexpectedly"));
            } else {
                // 编程错误和本地执行器故障不伪装成模型正常完成。
                signalError(failure);
            }
        }

        private void readResponse() throws Exception {
            ChatCompletionsStreamDecoder decoder = Objects.requireNonNull(
                    decoderFactory.get(), "stream decoder"
            );
            checkActive();

            CompletableFuture<HttpResponse<InputStream>> pending = httpClient.sendAsync(
                    request, HttpResponse.BodyHandlers.ofInputStream()
            );
            // 若取消与响应交错，即使 body 尚未绑定到本次状态，也必须关闭它。
            pending.whenComplete((response, failure) -> {
                if (response != null) {
                    boolean close;
                    synchronized (lock) {
                        close = cancelled || resourcesClosed;
                    }
                    if (close) {
                        closeBody(response.body());
                    }
                }
            });

            boolean cancelFuture;
            synchronized (lock) {
                cancelFuture = resourcesClosed;
                if (!cancelFuture) {
                    responseFuture = pending;
                }
            }
            if (cancelFuture) {
                pending.cancel(true);
                throw new Stopped();
            }

            HttpResponse<InputStream> response = pending.get();
            InputStream body = Objects.requireNonNull(response.body(), "response body");
            boolean close;
            synchronized (lock) {
                close = resourcesClosed;
                if (!close) {
                    responseBody = body;
                }
            }
            if (close) {
                closeBody(body);
                throw new Stopped();
            }

            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ProviderFailure(readHttpFailure(response, body));
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!"text/event-stream".equalsIgnoreCase(contentType.split(";", 2)[0].strip())) {
                throw new ProviderFailure(new LlmFailure(
                        "UNSUPPORTED_CONTENT_TYPE", "Model endpoint did not return SSE",
                        response.statusCode(), null, requestId(response)
                ));
            }
            String encoding = response.headers().firstValue("Content-Encoding").orElse("identity");
            if (!"identity".equalsIgnoreCase(encoding.strip())) {
                throw new ProviderFailure(new LlmFailure(
                        "UNSUPPORTED_CONTENT_ENCODING", "Compressed model streams are not supported"
                ));
            }

            startWatchdog();
            ChatCompletionsSseDecoder frames = new ChatCompletionsSseDecoder();
            SseLines lines = new SseLines(new BufferedReader(new InputStreamReader(
                    new ActivityInputStream(body),
                    StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
            )));

            long frameChars = 0;
            while (true) {
                checkActive();
                String line = lines.readLine();
                if (line == null) {
                    frames.endOfInput();
                    decoder.endOfInput();
                    return;
                }
                if (line.isEmpty()) {
                    frameChars = 0;
                } else if (line.equals("data") || line.startsWith("data:")
                        || line.startsWith("\uFEFFdata:")) {
                    frameChars += line.length() + 1L;
                    if (frameChars > MAX_FRAME_CHARS) {
                        throw tooLarge();
                    }
                }

                var data = frames.acceptLine(line);
                if (data.isPresent()) {
                    for (StreamChunk chunk : decoder.acceptData(data.orElseThrow())) {
                        emit(chunk, false);
                    }
                    if (decoder.hasFinished()) {
                        return;
                    }
                }
            }
        }

        private void checkActive() {
            synchronized (lock) {
                if (cancelled || protocolFailure != null || stopReason != null) {
                    throw new Stopped();
                }
            }
        }

        /** 错误正文按字节上限和总读取时限保护，不将正文写入异常。 */
        private LlmFailure readHttpFailure(
                HttpResponse<InputStream> response,
                InputStream body
        ) throws IOException {
            int status = response.statusCode();
            LlmFailure fallback = ERROR_DECODER.decodeHttpFailure(
                    status, null, retryAfter(response), requestId(response)
            );
            String encoding = response.headers().firstValue("Content-Encoding").orElse("identity");
            if (!ChatCompletionsErrorDecoder.canInspectBody(status)
                    || !"identity".equalsIgnoreCase(encoding.strip())) {
                return fallback;
            }

            ScheduledFuture<?> deadline = scheduler.schedule(() -> {
                synchronized (lock) {
                    if (cancelled || done || resourcesClosed || stopReason != null) {
                        return;
                    }
                    stopReason = new FinishReason.Error(fallback);
                    lock.notifyAll();
                }
                cleanup();
            }, idleTimeout.toNanos(), TimeUnit.NANOSECONDS);

            try {
                byte[] bytes = new ActivityInputStream(body).readNBytes(
                        ChatCompletionsErrorDecoder.MAX_ERROR_BODY_BYTES + 1
                );
                checkActive();
                return ERROR_DECODER.decodeHttpFailure(
                        status, bytes, fallback.providerRetryAfterMs(), fallback.requestId()
                );
            } catch (IOException readFailure) {
                // 正文读取失败不伪造上下文超限，取消或超时仍优先。
                checkActive();
                return fallback;
            } finally {
                deadline.cancel(false);
            }
        }

        /** 只有本工作线程调用，保证 onNext/onComplete/onError 不并发。 */
        private void emit(StreamChunk chunk, boolean terminal) throws InterruptedException {
            synchronized (lock) {
                while (demand == 0 && !cancelled && protocolFailure == null
                        && (terminal || stopReason == null)) {
                    lock.wait();
                }
            }
            synchronized (signalLock) {
                synchronized (lock) {
                    if (cancelled || done || protocolFailure != null
                            || (!terminal && stopReason != null)) {
                        throw new Stopped();
                    }
                    if (terminal && stopReason != null) {
                        chunk = new StreamChunk.Finish(stopReason);
                    }
                    if (demand != Long.MAX_VALUE) {
                        demand--;
                    }
                    if (chunk instanceof StreamChunk.Finish) {
                        finishDelivered = true;
                    }
                }
                try {
                    subscriber.onNext(chunk);
                } catch (RuntimeException | Error failure) {
                    cancel();
                    throw new Stopped();
                }
            }
        }

        private void finishWith(FinishReason reason) {
            try {
                emit(new StreamChunk.Finish(reason), true);
                signalComplete();
            } catch (Stopped ignored) {
                Throwable invalid;
                synchronized (lock) {
                    invalid = protocolFailure;
                }
                if (invalid != null) {
                    signalError(invalid);
                }
            } catch (InterruptedException failure) {
                signalError(failure);
                Thread.currentThread().interrupt();
            }
        }

        private void signalComplete() {
            synchronized (signalLock) {
                synchronized (lock) {
                    if (cancelled || done) {
                        return;
                    }
                    if (!finishDelivered) {
                        throw new IllegalStateException("Stream completed without Finish");
                    }
                    done = true;
                }
                try {
                    subscriber.onComplete();
                } catch (RuntimeException | Error ignored) {
                    // 资源已经清理，不再向抛出异常的订阅者发送其他信号。
                }
            }
        }

        private void signalError(Throwable failure) {
            synchronized (signalLock) {
                synchronized (lock) {
                    if (cancelled || done || finishDelivered) {
                        return;
                    }
                    done = true;
                }
                try {
                    subscriber.onError(failure);
                } catch (RuntimeException | Error ignored) {
                    // 不递归调用 onError，也不记录可能含凭据的任意异常内容。
                }
            }
        }

        private void startWatchdog() {
            long period = Math.max(TimeUnit.MILLISECONDS.toNanos(1),
                    Math.min(idleTimeout.toNanos() / 4, TimeUnit.SECONDS.toNanos(1)));
            ScheduledFuture<?> installed = scheduler.scheduleAtFixedRate(
                    this::checkIdle, period, period, TimeUnit.NANOSECONDS
            );
            boolean cancel;
            synchronized (lock) {
                cancel = resourcesClosed;
                if (!cancel) {
                    watchdog = installed;
                }
            }
            if (cancel) {
                installed.cancel(false);
            }
        }

        private void checkIdle() {
            synchronized (lock) {
                if (!readingNetwork || cancelled || done || finishDelivered
                        || System.nanoTime() - readStartedAt < idleTimeout.toNanos()) {
                    return;
                }
                // 在同一个锁内确定超时，不能把后来开始的新一轮读取误判超时。
                if (stopReason == null) {
                    stopReason = error("IDLE_TIMEOUT", "Model stream stopped sending data");
                    lock.notifyAll();
                }
            }
            cleanup();
        }

        private void cleanup() {
            CancellationToken.Registration currentRegistration;
            CompletableFuture<HttpResponse<InputStream>> currentFuture;
            InputStream currentBody;
            ScheduledFuture<?> currentWatchdog;
            synchronized (lock) {
                resourcesClosed = true;
                readingNetwork = false;
                currentRegistration = registration;
                registration = null;
                currentFuture = responseFuture;
                responseFuture = null;
                currentBody = responseBody;
                responseBody = null;
                currentWatchdog = watchdog;
                watchdog = null;
                lock.notifyAll();
            }
            // 关闭流和取消 future 可能触发同步回调，必须放在状态锁外。
            if (currentWatchdog != null) {
                currentWatchdog.cancel(false);
            }
            if (currentFuture != null) {
                currentFuture.cancel(true);
            }
            closeBody(currentBody);
            closeRegistration(currentRegistration);
        }

        /** 按实际字节读取计时，包括心跳和尚未组成完整文本行的字节。 */
        private final class ActivityInputStream extends FilterInputStream {

            private ActivityInputStream(InputStream input) {
                super(input);
            }

            private void beforeRead() {
                synchronized (lock) {
                    checkActive();
                    readStartedAt = System.nanoTime();
                    readingNetwork = true;
                }
            }

            private void afterRead() {
                synchronized (lock) {
                    readingNetwork = false;
                }
            }

            @Override
            public int read() throws IOException {
                beforeRead();
                try {
                    return in.read();
                } finally {
                    afterRead();
                }
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                beforeRead();
                try {
                    return in.read(bytes, offset, length);
                } finally {
                    afterRead();
                }
            }
        }
    }

    /** BufferedReader.readLine 本身不限制行长，因此在这里显式分行并限制长度。 */
    private static final class SseLines {
        private final BufferedReader reader;
        private boolean skipLf;

        private SseLines(BufferedReader reader) {
            this.reader = reader;
        }

        private String readLine() throws IOException, ProviderFailure {
            StringBuilder line = new StringBuilder();
            int value;
            while ((value = reader.read()) != -1) {
                if (skipLf) {
                    skipLf = false;
                    if (value == '\n') {
                        continue;
                    }
                }
                if (value == '\r') {
                    skipLf = true;
                    return line.toString();
                }
                if (value == '\n') {
                    return line.toString();
                }
                if (line.length() >= MAX_FRAME_CHARS) {
                    throw tooLarge();
                }
                line.append((char) value);
            }
            return line.isEmpty() ? null : line.toString();
        }
    }

    private static FinishReason.Error error(String code, String message) {
        return new FinishReason.Error(new LlmFailure(code, message));
    }

    private static Long retryAfter(HttpResponse<?> response) {
        String raw = response.headers().firstValue("Retry-After").orElse(null);
        if (raw == null) {
            return null;
        }
        try {
            long millis = raw.matches("\\d+(?:\\.\\d+)?")
                    ? new BigDecimal(raw).multiply(BigDecimal.valueOf(1000))
                            .setScale(0, RoundingMode.CEILING).longValueExact()
                    : Duration.between(Instant.now(), ZonedDateTime.parse(
                            raw, DateTimeFormatter.RFC_1123_DATE_TIME
                    ).toInstant()).toMillis();
            return millis > 0 ? millis : null;
        } catch (ArithmeticException | DateTimeParseException ignored) {
            return null;
        }
    }

    private static String requestId(HttpResponse<?> response) {
        String id = response.headers().firstValue("x-request-id")
                .or(() -> response.headers().firstValue("request-id"))
                .or(() -> response.headers().firstValue("x-deepseek-request-id"))
                .orElse(null);
        if (id == null || id.isBlank()
                || id.chars().anyMatch(c -> c < 0x20 || c >= 0x7f)) {
            return null;
        }
        return id.substring(0, Math.min(id.length(), 256));
    }

    private static Throwable unwrap(Throwable failure) {
        while (failure instanceof ExecutionException && failure.getCause() != null) {
            failure = failure.getCause();
        }
        return failure;
    }

    private static ProviderFailure tooLarge() {
        return new ProviderFailure(new LlmFailure(
                "RESPONSE_TOO_LARGE", "Model SSE event exceeds the size limit"
        ));
    }

    private static void closeBody(InputStream body) {
        if (body != null) {
            try {
                body.close();
            } catch (IOException | RuntimeException ignored) {
                // 不让清理失败覆盖已经确定的终结结果。
            }
        }
    }

    private static void closeRegistration(CancellationToken.Registration registration) {
        if (registration != null) {
            try {
                registration.close();
            } catch (RuntimeException ignored) {
                // 已取消/完成，不再发出第二个终结信号。
            }
        }
    }

    private static final class ProviderFailure extends Exception {
        private final LlmFailure failure;

        private ProviderFailure(LlmFailure failure) {
            super(failure.message());
            this.failure = failure;
        }
    }

    private static final class Stopped extends RuntimeException {
        private Stopped() {
            super(null, null, false, false);
        }
    }
}
