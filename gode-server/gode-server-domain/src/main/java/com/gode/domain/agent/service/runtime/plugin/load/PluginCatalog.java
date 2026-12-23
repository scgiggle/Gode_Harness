package com.gode.domain.agent.service.runtime.plugin.load;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.service.runtime.plugin.HarnessPlugin;
import com.gode.domain.agent.service.runtime.plugin.service.ServiceKey;
import java.util.*;
import java.util.function.Function;

/** Host-approved factories; catalog discovery does not run plugin setup or open external resources. */
public final class PluginCatalog {
    public record Definition(String id, Set<ServiceKey<?>> exports, Function<JsonNode, HarnessPlugin> factory) {
        public Definition {
            if (Objects.requireNonNull(id).isBlank()) throw new IllegalArgumentException("Plugin id is blank");
            exports = Set.copyOf(exports); Objects.requireNonNull(factory);
        }
    }
    private final Map<String, Definition> definitions = new LinkedHashMap<>();
    public void register(Definition definition) {
        if (definitions.putIfAbsent(definition.id(), definition) != null)
            throw new IllegalArgumentException("Duplicate plugin factory: " + definition.id());
    }
    public Definition require(String id) {
        Definition definition = definitions.get(id);
        if (definition == null) throw new IllegalArgumentException("Unknown plugin id: " + id);
        return definition;
    }
    public List<String> ids() { return List.copyOf(definitions.keySet()); }
    public String provider(ServiceKey<?> key) {
        var matches = definitions.values().stream().filter(definition -> definition.exports().contains(key)).toList();
        if (matches.size() != 1) throw new IllegalArgumentException("Expected one provider for service " + key.name() + ", found " + matches.size());
        return matches.get(0).id();
    }
}
