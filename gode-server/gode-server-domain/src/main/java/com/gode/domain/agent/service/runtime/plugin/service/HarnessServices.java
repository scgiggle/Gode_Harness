package com.gode.domain.agent.service.runtime.plugin.service;

import java.util.*;

/** 已发布能力的类型化目录；一次插件装配的全部导出原子发布，并由原注册身份撤销。 */
public final class HarnessServices {
    private record Binding(String owner, ServiceKey<?> key, Object value) {}
    private final Map<String, Binding> bindings = new LinkedHashMap<>();

    public synchronized <T> T require(ServiceKey<T> key) {
        Binding binding = find(key);
        return key.type().cast(binding.value());
    }

    /** 生命周期管理器使用 owner 将服务依赖解析成插件依赖。 */
    public synchronized String owner(ServiceKey<?> key) { return find(key).owner(); }

    private Binding find(ServiceKey<?> key) {
        Binding binding = bindings.get(Objects.requireNonNull(key).name());
        if (binding == null) throw new IllegalStateException("Required service is not registered: " + key.name());
        if (!binding.key().equals(key)) throw new IllegalStateException("Service type conflicts: " + key.name());
        return binding;
    }

    /** 注册前验证全部项目；任一冲突都不会发布本批中的其他服务。 */
    public synchronized Runnable publish(String owner, Map<ServiceKey<?>, Object> exports) {
        if (Objects.requireNonNull(owner).isBlank()) throw new IllegalArgumentException("Service owner is blank");
        Map<String, Binding> prepared = new LinkedHashMap<>();
        for (var item : exports.entrySet()) {
            var key = Objects.requireNonNull(item.getKey());
            Object value = Objects.requireNonNull(item.getValue());
            if (!key.type().isInstance(value)) throw new IllegalArgumentException("Invalid service type: " + key.name());
            if (bindings.containsKey(key.name()) || prepared.containsKey(key.name()))
                throw new IllegalStateException("Service already registered: " + key.name());
            prepared.put(key.name(), new Binding(owner, key, value));
        }
        bindings.putAll(prepared);
        return () -> {
            synchronized (HarnessServices.this) {
                prepared.forEach((name, binding) -> {
                    if (bindings.get(name) == binding) bindings.remove(name);
                });
            }
        };
    }
}
