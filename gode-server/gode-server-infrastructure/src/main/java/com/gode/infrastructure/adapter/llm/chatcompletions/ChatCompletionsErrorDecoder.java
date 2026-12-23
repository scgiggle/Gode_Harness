package com.gode.infrastructure.adapter.llm.chatcompletions;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.gode.domain.agent.model.valobj.llm.LlmFailure;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 将有界的服务端错误转换为稳定分类，不把任意响应正文带入日志或异常。
 * HTTP 仅在 400、413、422 的明确上下文错误上启用恢复；状态码本身不能证明超限。
 */
public final class ChatCompletionsErrorDecoder {

    public static final int MAX_ERROR_BODY_BYTES = 64 * 1024;

    private static final Pattern CONTEXT_CODE = Pattern.compile(
            "(?:^|[^a-z0-9])context[\\s_-](?:length|window)[\\s_-]"
                    + "(?:exceed(?:ed|s)?|overflow(?:ed)?|limit[\\s_-]exceeded)(?:$|[^a-z0-9])",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern MAX_CONTEXT = Pattern.compile(
            "\\b(?:maximum|max)(?:\\s+(?:allowed|supported))?\\s+context\\s+(?:length|window)\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TOO_LARGE = Pattern.compile(
            "\\b(?:request|prompt|input|messages?)\\s+(?:is\\s+|are\\s+)?too\\s+(?:large|long)"
                    + "\\s+for\\s+(?:(?:this|the)\\s+)?(?:model(?:'s)?\\s+)?context(?:\\s+window)?\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern TOO_LONG_FOR_MODEL = Pattern.compile(
            "\\b(?:input|prompt|request)\\s+(?:is\\s+)?too\\s+(?:long|large)\\s+for\\s+(?:this|the)\\s+model\\b",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern EXCEEDS_CONTEXT = Pattern.compile(
            "\\b(?:input|prompt|request|messages?)\\b.{0,40}"
                    + "\\b(?:exceed(?:s|ed)?|overflows?|is\\s+larger\\s+than)\\b.{0,40}"
                    + "\\b(?:the\\s+)?(?:model(?:'s)?\\s+)?context(?:\\s+(?:length|window))?\\b",
            Pattern.CASE_INSENSITIVE
    );

    private final ObjectReader reader;

    public ChatCompletionsErrorDecoder() {
        this(new ObjectMapper());
    }

    public ChatCompletionsErrorDecoder(ObjectMapper mapper) {
        reader = Objects.requireNonNull(mapper, "mapper").copy().reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    /** 只识别 error 对象中的 code、type、message，不搜索任意响应字段。 */
    public boolean isContextWindowExceeded(JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        JsonNode error = response.path("error");
        if (!error.isObject()) {
            return false;
        }
        return identifiesContextLimit(error.get("code"))
                || identifiesContextLimit(error.get("type"))
                || identifiesContextLimit(error.get("message"));
    }

    /** body 为 null、超长、非法 UTF-8 或不完整 JSON 时保留普通 HTTP 分类。 */
    public LlmFailure decodeHttpFailure(
            int status,
            byte[] body,
            Long retryAfterMs,
            String requestId
    ) {
        String code = httpCode(status);
        if (canInspectBody(status) && body != null && body.length <= MAX_ERROR_BODY_BYTES) {
            try {
                String json = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(body)).toString();
                if (isContextWindowExceeded(reader.readTree(json))) {
                    code = LlmFailure.CONTEXT_WINDOW_EXCEEDED;
                }
            } catch (IOException | IllegalArgumentException invalidBody) {
                // 错误正文不可信，解析失败不覆盖已知 HTTP 状态，也不回显正文。
            }
        }
        return new LlmFailure(code,
                LlmFailure.CONTEXT_WINDOW_EXCEEDED.equals(code)
                        ? "Model endpoint rejected input exceeding its context window"
                        : "Model endpoint returned HTTP " + status,
                status, retryAfterMs, requestId);
    }

    /** SSE 的 error 事件也走同一分类；不回显可能包含凭据的提供方 message。 */
    public LlmFailure decodeStreamingFailure(JsonNode response) {
        boolean overflow = isContextWindowExceeded(response);
        return new LlmFailure(
                overflow ? LlmFailure.CONTEXT_WINDOW_EXCEEDED : "PROVIDER_ERROR",
                overflow ? "Model endpoint rejected input exceeding its context window"
                        : "Provider reported a streaming error"
        );
    }

    public static boolean canInspectBody(int status) {
        return status == 400 || status == 413 || status == 422;
    }

    private static boolean identifiesContextLimit(JsonNode field) {
        if (field == null || !field.isTextual()) {
            return false;
        }
        String detail = field.textValue();
        return CONTEXT_CODE.matcher(detail).find()
                || MAX_CONTEXT.matcher(detail).find()
                || TOO_LARGE.matcher(detail).find()
                || TOO_LONG_FOR_MODEL.matcher(detail).find()
                || EXCEEDS_CONTEXT.matcher(detail).find();
    }

    private static String httpCode(int status) {
        if (status == 401 || status == 403) return "AUTH";
        if (status == 402) return "QUOTA";
        if (status == 429) return "RATE_LIMIT";
        if (status == 400 || status == 413 || status == 422) return "INVALID_REQUEST";
        if (status >= 500) return "SERVER";
        if (status >= 300 && status < 400) return "REDIRECT";
        return "HTTP_" + status;
    }
}
