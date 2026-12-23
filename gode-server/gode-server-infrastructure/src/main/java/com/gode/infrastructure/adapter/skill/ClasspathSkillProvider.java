package com.gode.infrastructure.adapter.skill;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.skill.*;
import com.gode.domain.agent.service.runtime.skill.ReadSkillResourceTool;
import java.io.*;
import java.util.*;

/** 内置 Skill 从 classpath 按需读取，打入 JAR 后无需提取到外部目录。 */
public final class ClasspathSkillProvider implements ISkillProvider {
    private final ClassLoader loader;
    private final SkillDocumentReader reader;
    private final List<String> names;

    public ClasspathSkillProvider(ClassLoader loader, List<String> names, int maxBytes) {
        this.loader = loader; this.names = List.copyOf(names); reader = new SkillDocumentReader(maxBytes);
        if (names.stream().anyMatch(name -> !SkillSummary.validName(name))) throw new IllegalArgumentException("内置 Skill 名称无效");
    }
    public String id() { return "bundled"; }
    private InputStream open(String name, String path) {
        if (!names.contains(name)) throw new IllegalArgumentException("内置 Skill 不存在");
        var input = loader.getResourceAsStream("agent/skills/" + name + "/" + path);
        if (input == null) throw new IllegalStateException("内置 Skill 文件不存在");
        return input;
    }
    public SkillCatalog list(CancellationToken cancellation) {
        List<SkillSummary> summaries = new ArrayList<>();
        for (String name : names) {
            try (var input = open(name, "SKILL.md")) {
                var summary = reader.summary(input, id(), cancellation);
                if (!summary.name().equals(name)) throw new IllegalStateException("内置 Skill 名称不匹配");
                summaries.add(summary);
            } catch (IOException unreadable) { throw new UncheckedIOException(unreadable); }
        }
        return new SkillCatalog(summaries, true);
    }
    public Optional<SkillDefinition> load(String name, CancellationToken cancellation) {
        if (!names.contains(name)) return Optional.empty();
        try (var input = open(name, "SKILL.md")) {
            var definition = reader.document(input, id(), cancellation);
            if (!definition.summary().name().equals(name)) throw new IllegalStateException("内置 Skill 名称不匹配");
            return Optional.of(definition);
        } catch (IOException unreadable) { throw new UncheckedIOException(unreadable); }
    }
    public SkillDefinition readResource(String name, String path, CancellationToken cancellation) {
        ReadSkillResourceTool.validatePath(path);
        SkillSummary summary;
        try (var input = open(name, "SKILL.md")) { summary = reader.summary(input, id(), cancellation); }
        catch (IOException unreadable) { throw new UncheckedIOException(unreadable); }
        try (var input = open(name, path)) { return new SkillDefinition(summary, reader.resource(input, cancellation)); }
        catch (IOException unreadable) { throw new UncheckedIOException(unreadable); }
    }
}
