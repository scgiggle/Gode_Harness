package com.gode.infrastructure.adapter.session;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.MessageSource;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;
import com.gode.domain.agent.model.valobj.session.TurnEndReason;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * Gode 自有 v1 日志格式。类型只允许已声明的 sealed 子类，不启用任意 Java 类反序列化。
 * 一行一个提交批次，避免崩溃时把摘要或工具裁剪的一半作为已提交事件恢复。
 */
public final class SessionEventJsonCodec {

    private static final int VERSION = 1;
    private final ObjectMapper mapper;

    public SessionEventJsonCodec() {
        mapper = JsonMapper.builder(JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).streamReadConstraints(
                        StreamReadConstraints.builder().maxStringLength(64 * 1024 * 1024).build()
                ).build())
                .disable(MapperFeature.AUTO_DETECT_IS_GETTERS)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .disable(SerializationFeature.INDENT_OUTPUT)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .build();
        for (Class<?> base : List.of(
                SessionEventData.class, Message.class, MessageSource.class,
                ContentBlock.class, SurfaceOp.class, TurnEndReason.class
        )) {
            mapper.addMixIn(base, TaggedType.class);
            for (Class<?> subtype : base.getPermittedSubclasses()) {
                mapper.registerSubtypes(new NamedType(subtype, subtype.getSimpleName()));
            }
        }
        SimpleModule time = new SimpleModule();
        time.addSerializer(Instant.class, new JsonSerializer<Instant>() {
            @Override
            public void serialize(Instant value, JsonGenerator out, SerializerProvider provider)
                    throws IOException {
                out.writeString(value.toString());
            }
        });
        time.addDeserializer(Instant.class, new JsonDeserializer<Instant>() {
            @Override
            public Instant deserialize(JsonParser input, DeserializationContext context)
                    throws IOException {
                if (!input.hasToken(com.fasterxml.jackson.core.JsonToken.VALUE_STRING)) {
                    throw new IOException("Event time must be an ISO-8601 string");
                }
                try {
                    return Instant.parse(input.getText());
                } catch (RuntimeException invalid) {
                    throw new IOException("Invalid event time");
                }
            }
        });
        mapper.registerModule(time);
    }

    public String encodeHeader(String sessionId) throws IOException {
        return mapper.writeValueAsString(new Header("gode-session", VERSION, sessionId));
    }

    public void validateHeader(String json, String sessionId) throws IOException {
        Header header = mapper.readValue(json, Header.class);
        if (header == null || !"gode-session".equals(header.format())
                || header.version() != VERSION || !sessionId.equals(header.sessionId())) {
            throw new IOException("Unsupported log format or mismatched session identity");
        }
    }

    public String encodeBatch(List<SessionEvent> events) throws IOException {
        return mapper.writeValueAsString(new Batch(List.copyOf(events)));
    }

    /** 与持久化格式一致的单条原始事件，供只读历史查询使用。 */
    public String encodeEvent(SessionEvent event) throws IOException {
        return mapper.writeValueAsString(event);
    }

    public List<SessionEvent> decodeBatch(String json) throws IOException {
        Batch batch = mapper.readValue(json, Batch.class);
        if (batch == null || batch.events() == null || batch.events().isEmpty()) {
            throw new IOException("Empty or invalid log batch");
        }
        return List.copyOf(batch.events());
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "_kind")
    private abstract static class TaggedType {
    }

    private record Header(String format, int version, String sessionId) {
    }

    private record Batch(List<SessionEvent> events) {
    }
}
