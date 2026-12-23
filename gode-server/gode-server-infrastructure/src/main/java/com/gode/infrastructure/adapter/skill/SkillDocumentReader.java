package com.gode.infrastructure.adapter.skill;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.skill.*;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** 发现阶段只读 YAML 头；加载阶段才读取有界的 UTF-8 正文。 */
final class SkillDocumentReader {
    private static final int MAX_HEADER_BYTES = 65536;
    private final int maxBytes;
    SkillDocumentReader(int maxBytes) { this.maxBytes = maxBytes; }

    SkillSummary summary(InputStream input, String provider, CancellationToken cancellation) throws IOException {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        String first = line(input, cancellation);
        if (first != null && first.startsWith("\uFEFF")) first = first.substring(1);
        if (!"---".equals(first)) throw new IllegalArgumentException("缺少 YAML 头");
        for (;;) {
            String line = line(input, cancellation);
            if (line == null) throw new IllegalArgumentException("YAML 头未结束");
            if (line.equals("---")) break;
            byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
            if (header.size() + bytes.length > MAX_HEADER_BYTES) throw new IllegalArgumentException("YAML 头过长");
            header.write(bytes);
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false); options.setMaxAliasesForCollections(20);
        options.setCodePointLimit(MAX_HEADER_BYTES); options.setNestingDepthLimit(30);
        Object parsed;
        try { parsed = new Yaml(new SafeConstructor(options)).load(header.toString(StandardCharsets.UTF_8)); }
        catch (RuntimeException invalidYaml) { throw new IllegalArgumentException("Skill YAML 无效", invalidYaml); }
        if (!(parsed instanceof Map<?, ?> data) || !(data.get("name") instanceof String name)
                || !(data.get("description") instanceof String description)) throw new IllegalArgumentException("缺少 name / description");
        for (String legacy : List.of("disableModelInvocation", "modelInvocable", "userInvocable"))
            if (data.containsKey(legacy)) throw new IllegalArgumentException("请使用 disable-model-invocation / user-invocable");
        Object when = data.get("whenToUse");
        if (when != null && !(when instanceof String)) throw new IllegalArgumentException("whenToUse 必须为文字");
        if (when instanceof String hint && !hint.isBlank()) description += " 使用时机：" + hint;
        return new SkillSummary(name, description, !bool(data, "disable-model-invocation", false),
                bool(data, "user-invocable", true), provider);
    }

    SkillDefinition document(InputStream input, String provider, CancellationToken cancellation) throws IOException {
        byte[] bytes = bounded(input, cancellation);
        var raw = new ByteArrayInputStream(bytes);
        var summary = summary(raw, provider, cancellation);
        int start = bytes.length - raw.available();
        String content = decode(Arrays.copyOfRange(bytes, start, bytes.length)).strip();
        return new SkillDefinition(summary, content);
    }

    String resource(InputStream input, CancellationToken cancellation) throws IOException {
        return decode(bounded(input, cancellation));
    }

    private byte[] bounded(InputStream input, CancellationToken cancellation) throws IOException {
        cancellation.throwIfCancelled();
        byte[] bytes = input.readNBytes(maxBytes + 1);
        cancellation.throwIfCancelled();
        if (bytes.length > maxBytes) throw new IllegalArgumentException("Skill 文件超出字节上限");
        return bytes;
    }

    private static String line(InputStream input, CancellationToken cancellation) throws IOException {
        cancellation.throwIfCancelled();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int next;
        while ((next = input.read()) != -1 && next != '\n') {
            if (bytes.size() >= MAX_HEADER_BYTES) throw new IllegalArgumentException("Skill 头行过长");
            bytes.write(next);
        }
        if (next == -1 && bytes.size() == 0) return null;
        String text = decode(bytes.toByteArray());
        return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
    }

    private static String decode(byte[] bytes) throws CharacterCodingException {
        String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        if (text.indexOf('\0') >= 0) throw new IllegalArgumentException("Skill 资源必须是 UTF-8 文本");
        return text;
    }

    private static boolean bool(Map<?, ?> data, String key, boolean fallback) {
        if (!data.containsKey(key)) return fallback;
        Object value = data.get(key);
        if (value instanceof Boolean flag) return flag;
        String text = String.valueOf(value).toLowerCase(Locale.ROOT);
        return switch (text) {
            case "true", "yes", "on", "1" -> true;
            case "false", "no", "off", "0" -> false;
            default -> throw new IllegalArgumentException(key + " 必须为布尔值");
        };
    }
}
