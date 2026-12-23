package com.gode.infrastructure.adapter.skill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.ISkillStateStore;
import com.gode.domain.agent.model.valobj.skill.SkillSummary;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/** 停用清单保存在 Skill 根目录，使用同目录临时文件和原子替换。 */
public final class FileSkillStateStore implements ISkillStateStore {
    private final Path root, file;
    private final ObjectMapper json;
    public FileSkillStateStore(Path root, ObjectMapper json) {
        this.root = root.toAbsolutePath().normalize();
        file = this.root.resolve(".library-state.json");
        this.json = json;
    }
    public synchronized Set<String> disabledNames() {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return Set.of();
        try {
            checkPaths();
            byte[] bytes;
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readNBytes(1000001); }
            if (bytes.length > 1000000) throw new IllegalStateException("Skill 状态文件过大");
            var data = json.readTree(bytes);
            if (data == null || !data.isObject() || !data.path("disabled").isArray() || data.path("disabled").size() > 10000)
                throw new IllegalStateException("Skill 状态文件格式异常");
            var result = new HashSet<String>();
            for (var name : data.path("disabled")) {
                if (!name.isTextual() || !SkillSummary.validName(name.asText())) throw new IllegalStateException("Skill 停用名称无效");
                result.add(name.asText());
            }
            return Set.copyOf(result);
        } catch (Exception failure) { throw new IllegalStateException("Skill 停用状态无法读取，请检查 Skill 数据目录", failure); }
    }
    public synchronized void saveDisabledNames(Set<String> names) {
        if (names.size() > 10000 || names.stream().anyMatch(name -> !SkillSummary.validName(name)))
            throw new IllegalArgumentException("Skill 停用清单无效或过大");
        Path staged = null;
        try {
            Files.createDirectories(root);
            checkPaths();
            staged = Files.createTempFile(root, ".skill-state-", ".tmp");
            var bytes = ByteBuffer.wrap(json.writeValueAsBytes(Map.of("disabled", new TreeSet<>(names))));
            try (var out = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                while (bytes.hasRemaining()) out.write(bytes);
                out.force(true);
            }
            checkPaths();
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception failure) { throw new IllegalStateException("Skill 状态保存未确认，请刷新核对后重试", failure); }
        finally { if (staged != null) try { Files.deleteIfExists(staged); } catch (Exception ignored) { } }
    }
    private void checkPaths() throws Exception {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.toRealPath().equals(root)
                || (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !file.toRealPath().equals(file))))
            throw new IllegalStateException("Skill 状态目录不能使用符号链接或 junction");
    }
}
