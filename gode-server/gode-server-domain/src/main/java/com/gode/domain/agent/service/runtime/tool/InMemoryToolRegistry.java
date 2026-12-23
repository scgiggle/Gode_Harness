package com.gode.domain.agent.service.runtime.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 内存工具注册表。
 * 支持动态注册与撤销；撤销注册不负责关闭工具资源或中断执行。
 */
public final class InMemoryToolRegistry {

    private final Map<String, RuntimeTool> tools = new LinkedHashMap<>();

    /** 创建空注册表。 */
    private final InMemoryToolRegistry parent;
    private final java.util.Set<String> allowed;
    private final java.util.function.BooleanSupplier open;
    public InMemoryToolRegistry(InMemoryToolRegistry parent, java.util.Set<String> allowed,
            java.util.function.BooleanSupplier open) {
        this.parent = parent; this.allowed = allowed == null ? null : java.util.Set.copyOf(allowed);
        this.open = Objects.requireNonNull(open);
    }
    private boolean permitted(String name) {
        return open.getAsBoolean() && (allowed == null || allowed.contains(name))
                && (parent == null || parent.permitted(name));
    }

    public InMemoryToolRegistry() { this(null, null, () -> true);
    }

    /** 保留原来的构造方式，兼容现有调用。 */
    public InMemoryToolRegistry(List<? extends RuntimeTool> definitions) {
        this();
        Objects.requireNonNull(definitions, "definitions");

        for (RuntimeTool tool : List.copyOf(definitions)) {
            register(tool);
        }
    }

    /** 注册工具，并返回撤销本次注册的句柄。 */
    public synchronized ToolRegistration register(RuntimeTool tool) {
        Objects.requireNonNull(tool, "tool");

        var schema = Objects.requireNonNull(
                tool.schema(),
                "tool.schema"
        );

        String name = schema.name();

        if (tools.containsKey(name)) {
            throw new IllegalArgumentException(
                    "Duplicate tool name: " + name
            );
        }

        if (!permitted(name)) throw new IllegalStateException("Tool is outside this scope: " + name);
        tools.put(name, tool);

        return new ToolRegistration() {

            /** 本次注册是否仍然有效。 */
            private boolean active = true;

            @Override
            public void close() {
                synchronized (InMemoryToolRegistry.this) {
                    // 同一个句柄重复关闭，不重复撤销。
                    if (!active) {
                        return;
                    }

                    active = false;

                    // 只撤销自己登记的工具。
                    if (tools.get(name) == tool) {
                        tools.remove(name);
                    }
                }
            }
        };
    }

    /** 根据工具名称查找具体工具。 */
    public synchronized Optional<RuntimeTool> lookup(String name) {
        Objects.requireNonNull(name, "name");

        if (!permitted(name)) return Optional.empty();
        RuntimeTool local = tools.get(name);
        return local != null ? Optional.of(local) : parent == null ? Optional.empty() : parent.lookup(name);
    }

    /** 按注册顺序返回当前工具的列表快照。 */
    public synchronized List<RuntimeTool> all() {
        Map<String, RuntimeTool> merged = new LinkedHashMap<>();
        if (parent != null) parent.all().forEach(tool -> merged.put(tool.schema().name(), tool));
        merged.putAll(tools);
        return merged.entrySet().stream().filter(entry -> permitted(entry.getKey())).map(Map.Entry::getValue).toList();
    }
}
