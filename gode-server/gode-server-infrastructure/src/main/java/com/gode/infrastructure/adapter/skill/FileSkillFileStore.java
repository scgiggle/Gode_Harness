package com.gode.infrastructure.adapter.skill;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.skill.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** 标准目录包的本地写入：版本比较、跨进程短锁、同目录临时文件及原子替换。 */
public final class FileSkillFileStore implements ISkillFileStore {
    private final Path root;
    private final int maxEntries;
    private final int maxBytes;
    private final SkillDocumentReader reader;

    public FileSkillFileStore(Path root, int maxEntries, int maxBytes) {
        if (maxEntries < 1 || maxEntries > 1024 || maxBytes < 1024 || maxBytes > 4194304)
            throw new IllegalArgumentException("Skill 存储预算无效");
        this.root = root.toAbsolutePath().normalize(); this.maxEntries = maxEntries; this.maxBytes = maxBytes;
        reader = new SkillDocumentReader(maxBytes);
    }

    public synchronized SkillFileSnapshot read(String name, String path, CancellationToken cancellation) {
        SkillFilePath.validate(name, path); cancellation.throwIfCancelled();
        try {
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return SkillFileSnapshot.missing();
            checkRoot();
            checkLayout(name, false, cancellation);
            return snapshot(target(name, path, false), cancellation);
        } catch (IOException failed) { throw error("SKILL_STORAGE_UNAVAILABLE", "无法读取本地 Skill 文件，请检查目录和文件权限。"); }
    }

    public synchronized SkillFileSnapshot save(String name, String path, String content, String baseVersion, CancellationToken cancellation) {
        SkillFilePath.validate(name, path);
        if (baseVersion == null || !baseVersion.matches("missing|[a-f0-9]{64}")) throw new IllegalArgumentException("需要 get 返回的 baseVersion");
        byte[] bytes = validateContent(name, path, content, cancellation);
        SkillFileSnapshot saved = new SkillFileSnapshot(true, content, version(bytes));
        Path staged = null;
        boolean commitAttempted = false;
        try {
            cancellation.throwIfCancelled();
            Files.createDirectories(root); checkRoot();
            Path lockPath = root.resolve(".skill-write.lock");
            checkExisting(lockPath);
            try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    FileLock lock = channel.tryLock()) {
                if (lock == null) throw error("SKILL_STORE_BUSY", "另一个进程正在保存 Skill，请稍后重新读取再保存。");
                cancellation.throwIfCancelled();
                checkLayout(name, path.equals("SKILL.md"), cancellation);
                Path file = target(name, path, false);
                var current = snapshot(file, cancellation);
                if (!current.version().equals(baseVersion))
                    throw error("SKILL_VERSION_CONFLICT", "文件已变化或已经存在，未写入。请 get 读取最新原文和 version，核对差异后再保存。");
                if (!path.equals("SKILL.md")) requirePrimary(name, cancellation);
                cancellation.throwIfCancelled();
                file = target(name, path, true);
                staged = Files.createTempFile(file.getParent(), ".skill-", ".tmp");
                try (FileChannel out = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    ByteBuffer buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) { cancellation.throwIfCancelled(); out.write(buffer); }
                    out.force(true);
                }
                // 临近提交再核实目标路径与版本。外部编辑器不参与本工具的进程锁。
                checkRoot(); target(name, path, false);
                if (!snapshot(file, cancellation).version().equals(baseVersion))
                    throw error("SKILL_VERSION_CONFLICT", "保存期间文件被修改，未覆盖。请重新读取并核对差异。");
                cancellation.throwIfCancelled();
                commitAttempted = true;
                Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return saved; // 提交后不再检查取消，向运行层结算已经发生的写入。
            }
        } catch (OverlappingFileLockException busy) {
            throw error("SKILL_STORE_BUSY", "另一个写入正在进行，请稍后重新读取再保存。");
        } catch (IOException failed) {
            throw error(commitAttempted ? "TOOL_OUTCOME_UNKNOWN" : "SKILL_STORAGE_UNAVAILABLE", commitAttempted
                    ? "Skill 提交结果无法确认，请先 get 核实内容和 version，勿自动重试写入。"
                    : "Skill 未提交，无法写入本地目录，请检查权限和可用空间。");
        } finally {
            if (staged != null) try { Files.deleteIfExists(staged); } catch (IOException ignored) { /* 不覆盖已提交结果。 */ }
        }
    }

    private byte[] validateContent(String name, String path, String content, CancellationToken cancellation) {
        cancellation.throwIfCancelled();
        if (content == null || content.length() > maxBytes) throw new IllegalArgumentException("Skill 文件超出字节上限");
        byte[] bytes;
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(content));
            bytes = new byte[encoded.remaining()]; encoded.get(bytes);
            if (bytes.length > maxBytes) throw new IllegalArgumentException("Skill 文件超出字节上限");
            if (path.equals("SKILL.md")) {
                var definition = reader.document(new ByteArrayInputStream(bytes), "local", cancellation);
                if (!definition.summary().name().equals(name)) throw new IllegalArgumentException("YAML name 必须与 Skill name 一致");
                if (definition.content().isBlank()) throw new IllegalArgumentException("Skill 指令正文不能为空");
            } else reader.resource(new ByteArrayInputStream(bytes), cancellation);
        } catch (IOException invalid) { throw new IllegalArgumentException("Skill 必须是有效 UTF-8 文本", invalid); }
        return bytes;
    }

    private SkillFileSnapshot snapshot(Path file, CancellationToken cancellation) throws IOException {
        cancellation.throwIfCancelled();
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return SkillFileSnapshot.missing();
        checkExisting(file);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("Skill 目标不是普通文件");
        byte[] bytes;
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readNBytes(maxBytes + 1); }
        String content = reader.resource(new ByteArrayInputStream(bytes), cancellation);
        return new SkillFileSnapshot(true, content, version(bytes));
    }

    private void requirePrimary(String name, CancellationToken cancellation) throws IOException {
        Path primary = target(name, "SKILL.md", false);
        if (!Files.exists(primary, LinkOption.NOFOLLOW_LINKS)) throw error("SKILL_PRIMARY_REQUIRED", "请先创建有效的 SKILL.md，再保存参考资料。");
        try (InputStream input = Files.newInputStream(primary, LinkOption.NOFOLLOW_LINKS)) {
            var summary = reader.summary(input, "local", cancellation);
            if (!summary.name().equals(name)) throw new IllegalArgumentException("包内 SKILL.md 的 name 与目标名称不符");
        }
    }

    /** 不另建同名目录去悄悄遮蔽已有平铺文件或非标准目录。 */
    private void checkLayout(String name, boolean creatingPrimary, CancellationToken cancellation) throws IOException {
        Path primary = root.resolve(name).resolve("SKILL.md");
        int candidates = 0;
        try (var paths = Files.list(root)) {
            Iterator<Path> entries = paths.iterator();
            while (entries.hasNext()) {
                cancellation.throwIfCancelled();
                Path entry = entries.next();
                if (entry.getFileName().toString().startsWith(".")) continue;
                Path file = Files.isDirectory(entry) ? entry.resolve("SKILL.md") : entry;
                if (!file.getFileName().toString().endsWith(".md") || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue;
                candidates++;
                if (file.equals(primary)) continue;
                // 与模型发现保持一致，只观察根目录内的来源，绝不通过链接写入。
                if (!file.toRealPath().startsWith(root.toRealPath())) continue;
                try (InputStream input = Files.newInputStream(file)) {
                    if (reader.summary(input, "local", cancellation).name().equals(name))
                        throw error("SKILL_LAYOUT_CONFLICT", "同名本地 Skill 位于平铺文件或其他目录，请先手动整理为 name/SKILL.md，未写入。");
                } catch (IllegalArgumentException invalidMetadata) { /* 无效的其他 Skill 不影响当前包保存。 */ }
            }
        }
        if (creatingPrimary && !Files.exists(primary, LinkOption.NOFOLLOW_LINKS) && candidates >= maxEntries)
            throw error("SKILL_CATALOG_FULL", "本地 Skill 目录已达上限，未创建新包。");
    }

    private Path target(String name, String relative, boolean createParents) throws IOException {
        Path file = root.resolve(name).resolve(relative).normalize();
        if (!file.startsWith(root)) throw new IllegalArgumentException("Skill 路径超出根目录");
        Path cursor = root;
        for (Path segment : root.relativize(file)) {
            cursor = cursor.resolve(segment);
            if (createParents && !cursor.equals(file) && !Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(cursor);
            checkExisting(cursor);
            if (!cursor.equals(file) && Files.exists(cursor, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(cursor, LinkOption.NOFOLLOW_LINKS))
                throw new IllegalArgumentException("Skill 路径父级不是目录");
        }
        return file;
    }

    private void checkRoot() throws IOException {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.toRealPath().equals(root))
            throw new IllegalArgumentException("Skill 写入根目录必须为实际目录，不能通过符号链接或 junction 写入");
    }

    private static void checkExisting(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && (Files.isSymbolicLink(path) || !path.toRealPath().equals(path)))
            throw new IllegalArgumentException("不能通过符号链接或 junction 读写 Skill 文件");
    }

    private static String version(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static SkillStorageException error(String code, String message) { return new SkillStorageException(code, message); }
}
