package com.gode.domain.agent.service.runtime.plugin.service;

import java.util.Objects;

/** 能力名称与接口类型；同名不同类型视为配置冲突，不进行未经检查的类型转换。 */
public record ServiceKey<T>(String name, Class<T> type) {
    public ServiceKey {
        if (Objects.requireNonNull(name, "name").isBlank()) throw new IllegalArgumentException("Service name is blank");
        Objects.requireNonNull(type, "type");
    }
}
