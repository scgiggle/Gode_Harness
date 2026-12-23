package com.gode.infrastructure.adapter.session;

import com.gode.domain.agent.adapter.port.ISessionLogStore;
import com.gode.domain.agent.adapter.port.ISessionHistorySource;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.MessageSource;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.service.runtime.session.SessionLog;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Comparator;
import java.time.Instant;

/**
 * 逐会话、只追加的 JSONL 文件存储。
 * 每行一批事件；带换行的完整行才算提交，文件尾的不完整行在下次追加前截去。
 * 每个实例对已打开的会话持有操作系统排他锁，直到 close，防止两个进程同时恢复或执行。
 */
public final class JsonlSessionLogStore implements com.gode.domain.agent.adapter.port.ISessionRepository {

    /** 包含批次结构的完整行上限，按 UTF-8 字节计算。 */
    public static final int MAX_BATCH_BYTES = 64 * 1024 * 1024;
    private final Path root;
    private final SessionEventJsonCodec codec = new SessionEventJsonCodec();
    private final Map<String, Handle> handles = new LinkedHashMap<>();
    private final java.util.Set<String> deletedIds = new java.util.HashSet<>();
    private boolean closed;

    public JsonlSessionLogStore(Path root) {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
    }

    public Path root() {
        return root;
    }

    @Override public String identity() { return root.toString(); }

    public Path logPath(String sessionId) {
        checkId(sessionId);
        return root.resolve(sessionId).resolve("session.jsonl");
    }

    @Override public synchronized boolean exists(String sessionId) {
        if (closed) throw new IllegalStateException("Session log store is closed");
        return Files.isRegularFile(logPath(sessionId), LinkOption.NOFOLLOW_LINKS);
    }

    /** 派生索引的只读目录快照；从不调用 handle/load，不创建目录或锁文件。 */
    @Override
    public synchronized List<Revision> listHistory(CancellationToken cancellation) {
        if (closed) throw new IllegalStateException("Session log store is closed");
        cancellation.throwIfCancelled();
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return List.of();
        List<Revision> revisions = new ArrayList<>();
        try (var directories = Files.list(root)) {
            for (Path directory : directories.toList()) {
                cancellation.throwIfCancelled();
                String id = directory.getFileName().toString();
                if (!id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) continue;
                try {
                    Path path = safeHistoryPath(id);
                    if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) revisions.add(historyRevision(id, path));
                } catch (java.nio.file.NoSuchFileException removed) {
                    // 刚刚被删除的会话不在这个观察点内。
                } catch (IllegalArgumentException unsafe) {
                    // 链接目录不属于此存储的历史语料。
                }
            }
        } catch (IOException failure) { throw storageFailure("Cannot observe history sources", failure); }
        revisions.sort(Comparator.comparing(Revision::sessionId));
        return List.copyOf(revisions);
    }

    @Override
    public synchronized Snapshot readHistory(Revision expected, CancellationToken cancellation) {
        if (closed) throw new IllegalStateException("Session log store is closed");
        cancellation.throwIfCancelled();
        checkId(expected.sessionId());
        try {
            Path path = safeHistoryPath(expected.sessionId());
            if (!expected.equals(historyRevision(expected.sessionId(), path)))
                throw new IOException("History changed before read");
            // 读取已提交完整批次，不取得写锁、不修复半行、不追加 recovery 事件。
            Handle snapshot = new Handle(path, null, null);
            read(snapshot, expected.sessionId(), cancellation);
            cancellation.throwIfCancelled();
            if (!expected.equals(historyRevision(expected.sessionId(), path)))
                throw new IOException("History changed during read");
            return new Snapshot(expected, snapshot.events);
        } catch (IOException failure) { throw storageFailure("Cannot read history snapshot", failure); }
    }

    private Path safeHistoryPath(String id) throws IOException {
        Path directory = root.resolve(id);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                || !directory.toRealPath().equals(root.toRealPath().resolve(id)))
            throw new IllegalArgumentException("History directory must be a real child");
        Path path = directory.resolve("session.jsonl");
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || !path.toRealPath().equals(directory.toRealPath().resolve("session.jsonl"))))
            throw new IllegalArgumentException("History log must be a real file");
        return path;
    }

    private static Revision historyRevision(String id, Path path) throws IOException {
        var attrs = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return new Revision(id, attrs.size() + ":" + attrs.lastModifiedTime() + ":" + attrs.fileKey());
    }

    private record HistoryFile(String sessionId, Path path, long modifiedAt) {}

    /** 删除会话内容并释放本实例的缓存；保留空锁文件，避免其他进程锁住不同的文件。 */
    public synchronized void delete(String sessionId) {
        if (closed) throw new IllegalStateException("Session log store is closed");
        checkId(sessionId);
        Path directory = root.resolve(sessionId);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("Session directory must be a real directory");
        Handle existing = handles.get(sessionId);
        try {
            if (existing != null) {
                Files.deleteIfExists(logPath(sessionId));
                deletedIds.add(sessionId);
                existing.failed = true; // 已持有旧 SessionLog 的调用者不能继续追加。
                existing.lockChannel.close();
                handles.remove(sessionId);
            } else {
                // 不解码日志，因此损坏的会话也能删除；排他锁阻止删除另一进程正在写的会话。
                try (FileChannel channel = FileChannel.open(directory.resolve("session.lock"),
                        StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    FileLock lease;
                    try { lease = channel.tryLock(); }
                    catch (OverlappingFileLockException busy) {
                        throw new IOException("Session is already open by another writer");
                    }
                    if (lease == null) throw new IOException("Session is already open by another writer");
                    try (lease) {
                        Files.deleteIfExists(logPath(sessionId));
                        deletedIds.add(sessionId);
                    }
                }
            }
        } catch (IOException failure) {
            throw storageFailure("Cannot delete session log", failure);
        }
    }

    /** 从持久日志获取历史，不创建会话、不取得写锁，也不触发中断恢复。 */
    public synchronized HistoryPage history(int offset, int limit) {
        if (closed) throw new IllegalStateException("Session log store is closed");
        if (offset < 0 || limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid history page");
        if (!Files.exists(root)) return new HistoryPage(List.of(), false, 0);
        List<HistoryFile> files = new ArrayList<>();
        try (var directories = Files.list(root)) {
            for (Path directory : directories.toList()) {
                String id = directory.getFileName().toString();
                // 桌面入口只接受 UUID；其他格式的旧实验日志不进入桌面列表。
                if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                        || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) continue;
                Path path = directory.resolve("session.jsonl");
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    files.add(new HistoryFile(id, path, Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()));
            }
        } catch (IOException failure) {
            throw storageFailure("Cannot list saved sessions", failure);
        }
        files.sort(Comparator.comparingLong(HistoryFile::modifiedAt).reversed().thenComparing(HistoryFile::sessionId));
        int start = Math.min(offset, files.size()), end = Math.min(start + limit, files.size());
        List<SessionSummary> summaries = new ArrayList<>();
        for (HistoryFile file : files.subList(start, end)) summaries.add(summarize(file));
        return new HistoryPage(List.copyOf(summaries), end < files.size(), end);
    }

    private SessionSummary summarize(HistoryFile file) {
        String updatedAt = Instant.ofEpochMilli(file.modifiedAt()).toString();
        try {
            Handle snapshot = handles.get(file.sessionId());
            if (snapshot == null) {
                snapshot = new Handle(file.path(), null, null);
                read(snapshot, file.sessionId());
            } else {
                if (snapshot.failed) throw new IOException("Session storage failed");
                checkUnchanged(snapshot);
            }
            String title = "新对话", preview = "还没有消息";
            int count = 0;
            boolean named = false;
            for (SessionEvent event : snapshot.events) {
                Message message;
                if (event.data() instanceof SessionEventData.UserMessage user
                        && user.message().source() instanceof MessageSource.User) {
                    message = user.message();
                    String question = firstText(message);
                    if (!named && !question.isBlank()) {
                        title = compact(question, 48);
                        named = true;
                    }
                } else if (event.data() instanceof SessionEventData.AssistantMessage assistant) {
                    message = assistant.message();
                } else continue;
                String text = firstText(message);
                if (!text.isBlank()) {
                    preview = compact(text, 100);
                    count++;
                }
            }
            return new SessionSummary(file.sessionId(), title, preview, updatedAt, count, true);
        } catch (IOException | RuntimeException failure) {
            // 单个日志损坏不阻断其他历史，也不修改或删除原文件。
            return new SessionSummary(file.sessionId(), "无法读取的会话", "请检查会话日志", updatedAt, 0, false);
        }
    }

    private static String firstText(Message message) {
        for (var block : message.content()) if (block instanceof TextBlock text) return text.text();
        return "";
    }

    private static String compact(String text, int maxCodePoints) {
        String clean = text.replaceAll("\\s+", " ").strip();
        if (clean.codePointCount(0, clean.length()) <= maxCodePoints) return clean;
        return clean.substring(0, clean.offsetByCodePoints(0, maxCodePoints)) + "…";
    }

    @Override
    public synchronized List<SessionEvent> load(String sessionId) {
        Handle handle = handle(sessionId);
        checkUnchanged(handle);
        return List.copyOf(handle.events);
    }

    @Override
    public synchronized void append(
            String sessionId,
            long expectedRevision,
            List<SessionEvent> events
    ) {
        List<SessionEvent> batch = List.copyOf(events);
        Handle handle = handle(sessionId);
        checkUnchanged(handle);
        if (handle.events.size() != expectedRevision) {
            throw new IllegalStateException("Session log revision conflict");
        }
        for (int i = 0; i < batch.size(); i++) {
            if (batch.get(i).seq() != expectedRevision + i) {
                throw new IllegalArgumentException("Appended events must have contiguous original sequences");
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        try {
            byte[] bytes = (codec.encodeBatch(batch) + "\n").getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_BATCH_BYTES) {
                throw new IllegalArgumentException("Session batch exceeds the UTF-8 byte limit");
            }
            if (!Files.exists(handle.path, LinkOption.NOFOLLOW_LINKS)) {
                materialize(handle);
            }
            try (FileChannel file = FileChannel.open(handle.path,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                // 尾部半行来自此前未完成的批次；不能把它与新一批拼成一行。
                file.truncate(handle.committedBytes);
                file.position(handle.committedBytes);
                try {
                    writeFully(file, ByteBuffer.wrap(bytes));
                    file.force(true);
                } catch (IOException failure) {
                    try {
                        file.truncate(handle.committedBytes);
                        file.force(true);
                    } catch (IOException rollback) {
                        failure.addSuppressed(rollback);
                    }
                    handle.failed = true;
                    throw failure;
                }
                handle.committedBytes = file.position();
                handle.observedBytes = handle.committedBytes;
            }
            handle.events.addAll(batch);
        } catch (IOException failure) {
            handle.failed = true;
            throw storageFailure("Cannot append session log", failure);
        }
    }

    private Handle handle(String sessionId) {
        if (closed) {
            throw new IllegalStateException("Session log store is closed");
        }
        checkId(sessionId);
        if (deletedIds.contains(sessionId)) throw new IllegalStateException("Session was deleted");
        Handle existing = handles.get(sessionId);
        if (existing != null) {
            if (existing.failed) {
                throw new IllegalStateException("Session log storage failed; close and reopen the store");
            }
            return existing;
        }
        FileChannel lockChannel = null;
        FileLock lease = null;
        try {
            Files.createDirectories(root);
            Path directory = root.resolve(sessionId);
            if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                    && (Files.isSymbolicLink(directory)
                    || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))) {
                throw new IOException("Session directory must be a real directory");
            }
            Files.createDirectories(directory);
            lockChannel = FileChannel.open(directory.resolve("session.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try {
                lease = lockChannel.tryLock();
            } catch (OverlappingFileLockException busy) {
                throw new IOException("Session is already open by another writer");
            }
            if (lease == null) {
                throw new IOException("Session is already open by another writer");
            }
            Handle opened = new Handle(logPath(sessionId), lockChannel, lease);
            read(opened, sessionId);
            handles.put(sessionId, opened);
            return opened;
        } catch (IOException | RuntimeException failure) {
            try {
                if (lease != null) lease.release();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            try {
                if (lockChannel != null) lockChannel.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            if (failure instanceof IOException io) {
                throw storageFailure("Cannot open session log (missing permission, busy, or invalid file)", io);
            }
            throw (RuntimeException) failure;
        }
    }

    private void read(Handle handle, String sessionId) throws IOException {
        read(handle, sessionId, null);
    }

    private void read(Handle handle, String sessionId, CancellationToken cancellation) throws IOException {
        if (!Files.exists(handle.path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!Files.isRegularFile(handle.path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Session log must be a regular file");
        }
        handle.observedBytes = Files.size(handle.path);
        try (InputStream input = new java.io.BufferedInputStream(Files.newInputStream(
                handle.path, LinkOption.NOFOLLOW_LINKS))) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            long position = 0;
            boolean header = false;
            int value;
            while ((value = input.read()) != -1) {
                position++;
                if (cancellation != null && (position & 8191) == 0) cancellation.throwIfCancelled();
                if (value != '\n') {
                    if (line.size() >= MAX_BATCH_BYTES - 1) {
                        throw new IOException("Session log line exceeds its byte limit");
                    }
                    line.write(value);
                    continue;
                }
                String json = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(line.toByteArray())).toString();
                if (!header) {
                    codec.validateHeader(json, sessionId);
                    header = true;
                } else {
                    handle.events.addAll(codec.decodeBatch(json));
                }
                handle.committedBytes = position;
                line.reset();
            }
            if (!header) {
                throw new IOException("Session log has no complete header");
            }
            // 不完整尾行不是已提交批次。读取不修改文件，在后续写入时再截断。
            SessionLog.restore(sessionId, handle.events);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid stored session events", failure);
        }
    }

    private void materialize(Handle handle) throws IOException {
        byte[] header = (codec.encodeHeader(handle.path.getParent().getFileName().toString())
                + "\n").getBytes(StandardCharsets.UTF_8);
        Path staged = Files.createTempFile(handle.path.getParent(), "session-", ".tmp");
        try {
            try (FileChannel file = FileChannel.open(staged, StandardOpenOption.WRITE)) {
                writeFully(file, ByteBuffer.wrap(header));
                file.force(true);
            }
            // 无 REPLACE_EXISTING，不能覆盖已有会话。
            Files.move(staged, handle.path);
            handle.committedBytes = header.length;
            handle.observedBytes = header.length;
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private void checkUnchanged(Handle handle) {
        try {
            if (Files.exists(handle.path, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(handle.path, LinkOption.NOFOLLOW_LINKS)
                        || Files.size(handle.path) != handle.observedBytes) {
                    handle.failed = true;
                    throw new IOException("Session log changed outside its writer");
                }
            } else if (handle.observedBytes != 0) {
                handle.failed = true;
                throw new IOException("Session log was removed outside its writer");
            }
        } catch (IOException failure) {
            throw storageFailure("Session log changed or cannot be inspected", failure);
        }
    }

    private static void writeFully(FileChannel file, ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) {
            file.write(bytes);
        }
    }

    private static void checkId(String sessionId) {
        if (sessionId == null || !sessionId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) {
            throw new IllegalArgumentException("Session id must be 1-128 ASCII letters, digits, '_' or '-'");
        }
    }

    private static UncheckedIOException storageFailure(String message, IOException cause) {
        return new UncheckedIOException(message, cause);
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        IOException failure = null;
        for (Handle handle : handles.values()) {
            try {
                handle.lockChannel.close(); // 同时释放操作系统锁。
            } catch (IOException closing) {
                if (failure == null) failure = closing;
                else failure.addSuppressed(closing);
            }
        }
        handles.clear();
        if (failure != null) {
            throw storageFailure("Cannot close session log store", failure);
        }
    }

    private static final class Handle {
        private final Path path;
        private final FileChannel lockChannel;
        @SuppressWarnings("unused")
        private final FileLock lease;
        private final List<SessionEvent> events = new ArrayList<>();
        private long committedBytes;
        private long observedBytes;
        private boolean failed;

        private Handle(Path path, FileChannel lockChannel, FileLock lease) {
            this.path = path;
            this.lockChannel = lockChannel;
            this.lease = lease;
        }
    }
}
