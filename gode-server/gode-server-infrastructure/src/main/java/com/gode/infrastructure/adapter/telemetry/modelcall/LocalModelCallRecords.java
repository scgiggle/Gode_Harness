package com.gode.infrastructure.adapter.telemetry.modelcall;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 单文件对应一次模型尝试；有界后台写入，失败不传播到 Agent。 */
public final class LocalModelCallRecords implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(LocalModelCallRecords.class.getName());
    private static final String FILE_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.json";
    final ModelCallRecordSettings settings;
    final ObjectMapper json;
    private final ThreadPoolExecutor writer;
    private final AtomicBoolean closed = new AtomicBoolean();

    public LocalModelCallRecords(ModelCallRecordSettings settings, ObjectMapper json) {
        this.settings = Objects.requireNonNull(settings);
        this.json = Objects.requireNonNull(json).copy();
        writer = !settings.enabled() ? null : new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(settings.queueCapacity()), task -> {
                    var thread = new Thread(task, "gode-model-call-records"); thread.setDaemon(true); return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }
    public boolean enabled() { return writer != null && !closed.get(); }
    public ModelCallCapture begin(String traceId, String spanId, boolean sampled, String role,
            String purpose, int attempt, GenerateOptions request) {
        if (!enabled()) return null;
        return new ModelCallCapture(this, traceId, spanId, sampled, role, purpose, attempt, request);
    }
    String enqueue(String id, byte[] data) {
        if (closed.get() || writer == null) return "dropped";
        try {
            writer.execute(() -> {
                try { persist(id, data); }
                catch (IOException | RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "模型调用调试记录未能保存；不影响对话");
                }
            });
            return "queued";
        } catch (RejectedExecutionException full) { return "dropped"; }
    }
    private void persist(String id, byte[] data) throws IOException {
        Path root = settings.directory();
        Files.createDirectories(root);
        Path destination = root.resolve(id + ".json");
        Path temporary = root.resolve(id + ".tmp");
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Record already exists");
        boolean created = false;
        try {
            try (var output = Files.newOutputStream(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                created = true; output.write(data);
            }
            try { Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, destination); }
        } finally { if (created) Files.deleteIfExists(temporary); }
        cleanup();
    }
    /** 仅清理本目录下属于本格式的普通文件，不跟随链接，不递归删除。 */
    private void cleanup() throws IOException {
        var files = new ArrayList<Path>();
        Instant cutoff = Instant.now().minus(settings.retentionDays(), ChronoUnit.DAYS);
        try (var entries = Files.newDirectoryStream(settings.directory(), "*.json")) {
            for (Path file : entries) {
                if (!file.getFileName().toString().matches(FILE_PATTERN) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                byte[] prefix;
                try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { prefix = input.readNBytes(128); }
                if (!java.util.regex.Pattern.compile("^\\s*\\{\\s*\"schema\"\\s*:\\s*\"gode-model-call/v1\"\\s*[,}]")
                        .matcher(new String(prefix, java.nio.charset.StandardCharsets.UTF_8)).find()) continue;
                if (Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff)) Files.deleteIfExists(file);
                else files.add(file);
            }
        }
        files.sort(Comparator.comparing(file -> {
            try { return Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant(); }
            catch (IOException gone) { return Instant.EPOCH; }
        }));
        for (int index = 0; index < files.size() - settings.maxFiles(); index++) Files.deleteIfExists(files.get(index));
    }
    public void close() {
        if (!closed.compareAndSet(false, true) || writer == null) return;
        writer.shutdown();
        try {
            if (!writer.awaitTermination(3, TimeUnit.SECONDS)) {
                writer.shutdownNow(); LOG.log(System.Logger.Level.WARNING, "模型调用调试队列未排空，部分记录可能缺失");
            }
        } catch (InterruptedException interrupted) { writer.shutdownNow(); Thread.currentThread().interrupt(); }
    }
}
