package com.gode.domain.agent.service.runtime.skill;

import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.skill.*;
import java.util.*;
import java.util.concurrent.CancellationException;

/** 按来源注册顺序合并目录，同名先注册者优先，包括其调用限制。 */
public final class SkillRegistry {
    private static final System.Logger LOG = System.getLogger(SkillRegistry.class.getName());
    private final Map<String, ISkillProvider> providers = new LinkedHashMap<>();
    private final int maxEntries;
    private final ISkillStateStore stateStore;
    private Set<String> disabled;

    public SkillRegistry(int maxEntries) {
        this(maxEntries, null);
    }

    public SkillRegistry(int maxEntries, ISkillStateStore stateStore) {
        if (maxEntries < 1 || maxEntries > 1024) throw new IllegalArgumentException("Skill 目录上限需为 1..1024");
        this.maxEntries = maxEntries;
        this.stateStore = stateStore;
        disabled = stateStore == null ? Set.of() : Set.copyOf(stateStore.disabledNames());
    }

    public synchronized Runnable register(ISkillProvider provider) {
        if (provider.id() == null || provider.id().isBlank()) throw new IllegalArgumentException("Skill 来源名称为空");
        if (providers.putIfAbsent(provider.id(), provider) != null) throw new IllegalArgumentException("Skill 来源重复");
        return () -> { synchronized (this) { providers.remove(provider.id(), provider); } };
    }

    private record Entry(SkillSummary summary, ISkillProvider provider) {}
    private record Observation(SortedMap<String, Entry> entries, boolean complete) {}

    private Observation observe(CancellationToken cancellation) {
        List<ISkillProvider> snapshot;
        synchronized (this) { snapshot = List.copyOf(providers.values()); }
        SortedMap<String, Entry> entries = new TreeMap<>();
        boolean complete = true;
        for (var provider : snapshot) {
            cancellation.throwIfCancelled();
            try {
                var catalog = provider.list(cancellation);
                complete &= catalog.complete();
                for (var summary : catalog.skills()) {
                    if (!provider.id().equals(summary.provider())) throw new IllegalStateException("Skill 来源不匹配");
                    entries.putIfAbsent(summary.name(), new Entry(summary, provider));
                }
            } catch (CancellationException cancelled) { throw cancelled; }
            catch (RuntimeException unavailable) {
                complete = false;
                LOG.log(System.Logger.Level.WARNING, "Skill 来源发现失败：" + provider.id());
            }
        }
        if (entries.size() > maxEntries) {
            complete = false;
            while (entries.size() > maxEntries) entries.remove(entries.lastKey());
        }
        cancellation.throwIfCancelled();
        return new Observation(entries, complete);
    }

    public SkillCatalog catalog(CancellationToken cancellation) {
        var view = observe(cancellation);
        return new SkillCatalog(view.entries().values().stream().filter(entry -> enabled(entry.summary().name()))
                .map(Entry::summary).toList(), view.complete());
    }

    /** 管理页面能查看停用条目，模型目录不包含它们。 */
    public SkillCatalog libraryCatalog(CancellationToken cancellation) {
        var view = observe(cancellation);
        return new SkillCatalog(view.entries().values().stream().map(this::summary).toList(), view.complete());
    }

    private synchronized boolean enabled(String name) { return !disabled.contains(name); }

    private SkillSummary summary(Entry entry) {
        var item = entry.summary();
        return new SkillSummary(item.name(), item.description(), item.modelInvocable(), item.userInvocable(),
                item.provider(), enabled(item.name()), entry.provider().removable());
    }

    public synchronized void setEnabled(String name, boolean value, CancellationToken cancellation) {
        requireEntry(name, cancellation);
        var next = new HashSet<>(disabled);
        if (value) next.remove(name); else next.add(name);
        cancellation.throwIfCancelled();
        if (stateStore != null) stateStore.saveDisabledNames(Set.copyOf(next));
        disabled = Set.copyOf(next);
    }

    public synchronized void remove(String name, CancellationToken cancellation) {
        Entry entry = requireEntry(name, cancellation);
        if (!entry.provider().removable()) throw new IllegalArgumentException("内置 Skill 不支持删除，可选择停用");
        // 先停用，删除过程中及同名内置条目回落时都不会重新参与模型加载。
        setEnabled(name, false, cancellation);
        entry.provider().remove(name, cancellation);
    }

    private Entry requireEntry(String name, CancellationToken cancellation) {
        if (!SkillSummary.validName(name)) throw new IllegalArgumentException("Skill 名称无效");
        Entry entry = observe(cancellation).entries().get(name);
        if (entry == null) throw new IllegalArgumentException("Skill 已移除或暂不可用，请刷新列表");
        return entry;
    }

    public Optional<SkillDefinition> inspect(String name, CancellationToken cancellation) {
        return loadDefinition(name, cancellation, true);
    }

    public Optional<SkillDefinition> load(String name, CancellationToken cancellation) {
        return loadDefinition(name, cancellation, false);
    }

    private Optional<SkillDefinition> loadDefinition(String name, CancellationToken cancellation, boolean inspect) {
        if (!SkillSummary.validName(name)) throw new IllegalArgumentException("Skill 名称无效");
        Entry entry = observe(cancellation).entries().get(name);
        if (entry == null || (!inspect && !enabled(name))) return Optional.empty();
        var definition = entry.provider().load(name, cancellation);
        cancellation.throwIfCancelled();
        synchronized (this) {
            if (providers.get(entry.provider().id()) != entry.provider()) throw new IllegalStateException("Skill 来源已停用");
            if (!inspect && !enabled(name)) return Optional.empty();
        }
        if (definition.isPresent() && (!name.equals(definition.get().summary().name())
                || !entry.provider().id().equals(definition.get().summary().provider())))
            throw new IllegalStateException("Skill 定义已变化，请重试加载");
        return inspect ? definition.map(value -> new SkillDefinition(summary(entry), value.content())) : definition;
    }

    public SkillDefinition readResource(String name, String path, CancellationToken cancellation) {
        Entry entry = observe(cancellation).entries().get(name);
        if (entry == null || !enabled(name)) throw new IllegalArgumentException("Skill 不存在或已停用");
        var content = entry.provider().readResource(name, path, cancellation);
        if (!name.equals(content.summary().name()) || !entry.provider().id().equals(content.summary().provider()))
            throw new IllegalStateException("Skill 资源归属不匹配");
        cancellation.throwIfCancelled();
        synchronized (this) {
            if (providers.get(entry.provider().id()) != entry.provider()) throw new IllegalStateException("Skill 来源已停用");
            if (!enabled(name)) throw new IllegalArgumentException("Skill 已停用，不能读取资源");
        }
        return content;
    }
}
