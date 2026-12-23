package com.gode.infrastructure.adapter.workbench.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.workbench.plugin.adapter.repository.IWorkbenchPluginRepository;
import com.gode.domain.workbench.plugin.model.entity.WorkbenchPlugin;
import com.gode.domain.workbench.plugin.model.valobj.PluginBundle;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** 每个插件一个 JSON 包，原子替换；整个仓库持有进程锁，不与会话日志混放。 */
public final class FileWorkbenchPluginRepository implements IWorkbenchPluginRepository, AutoCloseable {
    private final Path root;
    private final ObjectMapper json;
    private final FileChannel lock;
    private boolean closed;

    public FileWorkbenchPluginRepository(Path root, ObjectMapper json) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        this.json = json;
        Files.createDirectories(this.root);
        if (Files.isSymbolicLink(this.root)) throw new IOException("插件目录不能是符号链接");
        lock = FileChannel.open(this.root.resolve("plugins.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (lock.tryLock() == null) throw new IOException("插件目录正在被其他后端占用");
        } catch (IOException | RuntimeException failure) { lock.close(); throw failure; }
    }

    @Override public synchronized List<WorkbenchPlugin> findAll() {
        checkOpen();
        try (var files = Files.list(root)) {
            return files.filter(p -> p.getFileName().toString().matches("[a-z][a-z0-9-]{0,63}\\.json"))
                    .map(p -> read(p.getFileName().toString().replaceFirst("\\.json$", "")))
                    .sorted(Comparator.comparing(WorkbenchPlugin::updatedAt).reversed()).toList();
        } catch (IOException failure) { throw new UncheckedIOException("无法读取插件目录", failure); }
    }

    @Override public synchronized Optional<WorkbenchPlugin> findById(String id) {
        Path file = path(id);
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? Optional.of(read(id)) : Optional.empty();
    }

    private WorkbenchPlugin read(String id) {
        Path file = path(id);
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 1_000_000)
                throw new IOException("插件包不是普通文件或过大");
            var plugin = json.readValue(Files.readString(file), WorkbenchPlugin.class);
            if (!plugin.bundle().id().equals(id)) throw new IOException("插件包 ID 与文件名不一致");
            return plugin;
        } catch (IOException failure) { throw new UncheckedIOException("无法读取插件：" + id, failure); }
    }

    @Override public synchronized void save(WorkbenchPlugin plugin) {
        Path file = path(plugin.bundle().id());
        Path staged = null;
        try {
            if (Files.isSymbolicLink(file)) throw new IOException("插件文件不能是符号链接");
            staged = Files.createTempFile(root, ".plugin-", ".tmp");
            byte[] bytes = json.writeValueAsBytes(plugin);
            try (FileChannel out = FileChannel.open(staged, StandardOpenOption.WRITE)) {
                var buffer = java.nio.ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) out.write(buffer);
                out.force(true);
            }
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException failure) { throw new UncheckedIOException("无法保存插件", failure); }
        finally {
            if (staged != null) try { Files.deleteIfExists(staged); }
            catch (IOException ignored) { /* 已提交的目标文件不受临时文件清理影响。 */ }
        }
    }

    @Override public synchronized void delete(String id) {
        try { Files.deleteIfExists(path(id)); }
        catch (IOException failure) { throw new UncheckedIOException("无法删除插件", failure); }
    }

    private Path path(String id) {
        checkOpen();
        PluginBundle.requireId(id);
        return root.resolve(id + ".json");
    }
    private void checkOpen() { if (closed) throw new IllegalStateException("插件仓库已关闭"); }
    @Override public synchronized void close() throws IOException { closed = true; lock.close(); }
}
