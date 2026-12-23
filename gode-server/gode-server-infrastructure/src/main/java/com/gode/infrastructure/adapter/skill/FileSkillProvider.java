package com.gode.infrastructure.adapter.skill;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.skill.*;
import com.gode.domain.agent.service.runtime.skill.ReadSkillResourceTool;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** 本机指定根目录中的顶层目录包或平铺 .md 文件，每次发现只解析头信息，不缓存正文。 */
public final class FileSkillProvider implements ISkillProvider {
    private static final System.Logger LOG = System.getLogger(FileSkillProvider.class.getName());
    private final Path root;
    private final int maxEntries;
    private final SkillDocumentReader reader;
    private record Candidate(Path path, boolean bundle, SkillSummary summary) {}
    private record Discovery(Map<String, Candidate> entries, boolean complete) {}

    public FileSkillProvider(Path root, int maxEntries, int maxBytes) {
        this.root = root.toAbsolutePath().normalize(); this.maxEntries = maxEntries;
        reader = new SkillDocumentReader(maxBytes);
    }
    public String id() { return "local"; }
    public boolean removable() { return true; }

    /** 只移动已发现的顶层包或平铺文件到根目录内的回收区，不递归访问包内链接。 */
    public void remove(String name, CancellationToken cancellation) {
        if (!SkillSummary.validName(name)) throw new IllegalArgumentException("Skill 名称无效");
        try {
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.toRealPath().equals(root))
                throw new IllegalArgumentException("Skill 删除根目录必须为实际目录，不能通过符号链接或 junction 操作");
            Path lockPath = root.resolve(".skill-write.lock");
            if (Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS) && !lockPath.toRealPath().equals(lockPath))
                throw new IllegalArgumentException("Skill 写入锁不能使用链接");
            try (var channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    var lock = channel.tryLock()) {
                if (lock == null) throw new IllegalStateException("Skill 正在写入，请稍后重试删除");
                Candidate item = discover(cancellation).entries().get(name);
                if (item == null) throw new IllegalArgumentException("Skill 已移除，请刷新列表");
                Path target = (item.bundle() ? item.path().getParent() : item.path()).toAbsolutePath().normalize();
                if (target.equals(root) || !target.getParent().equals(root) || !target.toRealPath().equals(target)
                        || !item.path().toRealPath().equals(item.path()))
                    throw new IllegalArgumentException("Skill 删除目标必须是根目录内的实际文件或目录");
                Path trash = root.resolve(".trash");
                if (!Files.exists(trash, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(trash);
                if (!Files.isDirectory(trash, LinkOption.NOFOLLOW_LINKS) || !trash.toRealPath().equals(trash))
                    throw new IllegalArgumentException("Skill 回收目录不能使用链接");
                Path destination = trash.resolve(UUID.randomUUID() + "-" + target.getFileName()).normalize();
                if (!destination.startsWith(trash) || !target.startsWith(root)) throw new IllegalArgumentException("Skill 删除路径无效");
                cancellation.throwIfCancelled();
                Files.move(target, destination, StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (OverlappingFileLockException busy) { throw new IllegalStateException("Skill 正在写入，请稍后重试删除"); }
        catch (IOException failure) { throw new IllegalStateException("Skill 删除未确认，请刷新列表核对；该 Skill 已停用", failure); }
    }

    private Discovery discover(CancellationToken cancellation) {
        Map<String, Candidate> found = new LinkedHashMap<>();
        boolean complete = true;
        cancellation.throwIfCancelled();
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return new Discovery(found, true);
        try {
            Path base = root.toRealPath();
            List<Path> entries;
            try (var stream = Files.list(base)) {
                entries = stream.filter(path -> !path.getFileName().toString().startsWith("."))
                        .filter(path -> Files.isDirectory(path) ? Files.exists(path.resolve("SKILL.md"), LinkOption.NOFOLLOW_LINKS)
                                : path.getFileName().toString().endsWith(".md"))
                        .sorted().limit((long) maxEntries + 1).toList();
            }
            if (entries.size() > maxEntries) { complete = false; entries = entries.subList(0, maxEntries); }
            for (Path entry : entries) {
                cancellation.throwIfCancelled();
                boolean bundle = Files.isDirectory(entry);
                if (!bundle && !entry.getFileName().toString().endsWith(".md")) continue;
                Path file = bundle ? entry.resolve("SKILL.md") : entry;
                if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    Path real = contained(file, base);
                    try (var input = Files.newInputStream(real)) {
                        var summary = reader.summary(input, id(), cancellation);
                        if (found.putIfAbsent(summary.name(), new Candidate(file, bundle, summary)) != null)
                            LOG.log(System.Logger.Level.WARNING, "本地 Skill 同名，仅保留排序第一项：" + summary.name());
                    }
                } catch (IllegalArgumentException invalid) {
                    LOG.log(System.Logger.Level.WARNING, "忽略无效 Skill：" + file + "（" + invalid.getMessage() + "）");
                } catch (IOException unreadable) {
                    complete = false;
                    LOG.log(System.Logger.Level.WARNING, "Skill 无法读取：" + file);
                }
            }
        } catch (IOException unavailable) { throw new UncheckedIOException("Skill 根目录无法读取", unavailable); }
        return new Discovery(found, complete);
    }

    public SkillCatalog list(CancellationToken cancellation) {
        var view = discover(cancellation);
        return new SkillCatalog(view.entries().values().stream().map(Candidate::summary).toList(), view.complete());
    }

    public Optional<SkillDefinition> load(String name, CancellationToken cancellation) {
        Candidate candidate = discover(cancellation).entries().get(name);
        if (candidate == null) return Optional.empty();
        try (var input = Files.newInputStream(contained(candidate.path(), root.toRealPath()))) {
            var definition = reader.document(input, id(), cancellation);
            if (!definition.summary().name().equals(name)) throw new IllegalArgumentException("Skill 名称已变化");
            return Optional.of(definition);
        } catch (IOException unavailable) { throw new UncheckedIOException("Skill 正文无法读取", unavailable); }
    }

    public SkillDefinition readResource(String name, String relativePath, CancellationToken cancellation) {
        ReadSkillResourceTool.validatePath(relativePath);
        Candidate candidate = discover(cancellation).entries().get(name);
        if (candidate == null || !candidate.bundle()) throw new IllegalArgumentException("资源只支持目录包 Skill");
        try {
            Path base = contained(candidate.path().getParent(), root.toRealPath());
            Path file = contained(base.resolve(relativePath), base);
            SkillSummary current;
            try (var input = Files.newInputStream(contained(candidate.path(), root.toRealPath()))) {
                current = reader.summary(input, id(), cancellation);
            }
            if (!current.name().equals(name)) throw new IllegalArgumentException("Skill 名称已变化");
            try (var input = Files.newInputStream(file)) {
                return new SkillDefinition(current, reader.resource(input, cancellation));
            }
        } catch (IOException unavailable) { throw new UncheckedIOException("Skill 资源无法读取", unavailable); }
    }

    private static Path contained(Path file, Path base) throws IOException {
        Path real = file.toRealPath();
        if (!real.startsWith(base)) throw new IllegalArgumentException("Skill 路径超出指定目录");
        return real;
    }
}
