package com.gode.infrastructure.adapter.tool.output;

import com.fasterxml.jackson.databind.*;
import com.gode.domain.agent.adapter.port.IToolOutputStore;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.StandardOpenOption.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** 与 session.jsonl 同目录的不可变正文附件；manifest 最后原子提交，不暴露任意文件读取。 */
public final class FileToolOutputStore implements IToolOutputStore {
    private final Path root;
    private final ObjectMapper json;
    public FileToolOutputStore(Path sessionRoot, ObjectMapper json) {
        this.root = Objects.requireNonNull(sessionRoot).toAbsolutePath().normalize();
        this.json = Objects.requireNonNull(json);
    }
    @Override public synchronized Reference saveText(String sessionId, String toolName, String callId, String text) {
        String id = UUID.randomUUID().toString();
        Path content = null, manifest = null;
        try {
            Path session = sessionDirectory(sessionId, true), directory = outputDirectory(session, true);
            var encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(text));
            byte[] bytes = new byte[encoded.remaining()]; encoded.get(bytes);
            int characters = text.codePointCount(0, text.length());
            content = directory.resolve(id + ".txt"); manifest = directory.resolve(id + ".json");
            var metadata = json.createObjectNode().put("version", 1).put("sessionId", sessionId).put("outputId", id)
                    .put("toolName", toolName).put("callId", callId).put("characters", characters).put("bytes", bytes.length);
            byte[] metadataBytes = json.writeValueAsBytes(metadata);
            if (metadataBytes.length > 16384) throw new IOException("结果元数据过大");
            atomicWrite(content, bytes);
            atomicWrite(manifest, metadataBytes);
            return new Reference(id, characters, bytes.length);
        } catch (IOException failure) {
            removeOwnFile(content); removeOwnFile(manifest);
            throw new IllegalStateException("无法保存工具结果附件", failure);
        }
    }
    @Override public synchronized Page readText(String sessionId, String outputId, long offset, int limit) {
        checkOutputId(outputId);
        if (offset < 0 || offset > Integer.MAX_VALUE || limit < 1 || limit > 4096)
            throw new IllegalArgumentException("结果读取范围错误");
        try {
            Path directory = outputDirectory(sessionDirectory(sessionId, true), false);
            Path manifest = directory.resolve(outputId + ".json"), content = directory.resolve(outputId + ".txt");
            checkFile(manifest); checkFile(content);
            if (Files.size(manifest) > 16384) throw new IOException("结果元数据过大");
            JsonNode meta = json.readTree(Files.readAllBytes(manifest));
            if (meta == null || meta.path("version").asInt() != 1 || !meta.path("sessionId").asText().equals(sessionId)
                    || !meta.path("outputId").asText().equals(outputId) || !meta.path("characters").isIntegralNumber() || !meta.path("characters").canConvertToInt()
                    || meta.path("characters").asInt() < 0 || !meta.path("bytes").isIntegralNumber()
                    || meta.path("bytes").asLong(-1) != Files.size(content)) throw new IOException("结果元数据不匹配");
            long total = meta.path("characters").asLong();
            if (offset > total) throw new IllegalArgumentException("偏移超过结果长度");
            long next = offset;
            StringBuilder page = new StringBuilder();
            // 不把完整大文件重新载入内存；码点偏移不会切开 emoji 或汉字。
            try (var channel = FileChannel.open(content, READ, NOFOLLOW_LINKS);
                 Reader reader = new BufferedReader(Channels.newReader(channel, StandardCharsets.UTF_8.newDecoder()
                         .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT), 8192))) {
                for (long i = 0; i < offset; i++) if (readCodePoint(reader) < 0) throw new EOFException();
                while (next < total && next - offset < limit) {
                    int cp = readCodePoint(reader); if (cp < 0) throw new EOFException();
                    page.appendCodePoint(cp); next++;
                }
            }
            return new Page(outputId, offset, next, total, next < total, page.toString());
        } catch (IOException failure) { throw new IllegalStateException("无法读取本会话工具结果", failure); }
    }
    @Override public synchronized void deleteSession(String sessionId) {
        try {
            Path session = sessionDirectory(sessionId, false);
            Path directory = session.resolve("tool-results");
            if (!Files.exists(directory, NOFOLLOW_LINKS)) return;
            outputDirectory(session, false);
            // 仅清理已校验会话目录下这一层结果文件，不遍历其他目录或跟随链接。
            try (var entries = Files.list(directory)) {
                for (Path entry : entries.toList()) {
                    if (!entry.normalize().getParent().equals(directory) || Files.isDirectory(entry, NOFOLLOW_LINKS))
                        throw new IOException("不支持的结果目录内容");
                    Files.deleteIfExists(entry);
                }
            }
            Files.deleteIfExists(directory);
        } catch (IOException failure) { throw new IllegalStateException("无法清理会话工具结果", failure); }
    }
    private Path sessionDirectory(String id, boolean requireLog) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) throw new IllegalArgumentException("会话标识错误");
        Path directory = root.resolve(id).normalize();
        if (!directory.getParent().equals(root) || Files.isSymbolicLink(root) || Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("会话目录不可用");
        if (requireLog) checkFile(directory.resolve("session.jsonl"));
        return directory;
    }
    private static Path outputDirectory(Path session, boolean create) throws IOException {
        Path directory = session.resolve("tool-results");
        if (Files.isSymbolicLink(directory)) throw new IOException("结果目录不能是链接");
        if (create && !Files.exists(directory, NOFOLLOW_LINKS)) Files.createDirectory(directory);
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("结果目录不可用");
        return directory;
    }
    private static void checkOutputId(String id) {
        if (id == null || !id.matches("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))
            throw new IllegalArgumentException("结果标识错误");
    }
    private static void checkFile(Path path) throws IOException {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("结果文件不可用");
    }
    private static int readCodePoint(Reader reader) throws IOException {
        int first = reader.read(); if (first < 0) return -1;
        if (!Character.isHighSurrogate((char) first)) return first;
        int second = reader.read(); if (second < 0 || !Character.isLowSurrogate((char) second)) throw new IOException("非法 Unicode 正文");
        return Character.toCodePoint((char) first, (char) second);
    }
    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        Path temp = target.resolveSibling(target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            try (var channel = FileChannel.open(temp, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(temp); }
    }
    private static void removeOwnFile(Path file) { if (file != null) try { Files.deleteIfExists(file); } catch (IOException ignored) {} }
}
