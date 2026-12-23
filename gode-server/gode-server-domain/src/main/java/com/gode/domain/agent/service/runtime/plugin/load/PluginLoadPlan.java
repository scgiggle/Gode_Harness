package com.gode.domain.agent.service.runtime.plugin.load;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.*;

/** Configuration changes selection, not arbitrary Java class names. Unknown fields/IDs fail startup. */
public record PluginLoadPlan(Map<String, Entry> entries) {
    public record Entry(boolean enabled, JsonNode config) {
        public Entry { config = Objects.requireNonNull(config).deepCopy(); if (!config.isObject()) throw new IllegalArgumentException("Plugin config must be an object"); }
        @Override public JsonNode config() { return config.deepCopy(); }
    }
    public PluginLoadPlan { entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries)); }
    public static PluginLoadPlan empty() { return new PluginLoadPlan(Map.of()); }
    public static PluginLoadPlan parse(JsonNode root) {
        if (root == null || !root.isObject() || root.size() != 1 || !root.path("plugins").isArray())
            throw new IllegalArgumentException("Plugin configuration requires only a plugins array");
        var entries = new LinkedHashMap<String, Entry>();
        if (root.path("plugins").size() > 64) throw new IllegalArgumentException("Too many configured plugins");
        for (var node : root.path("plugins")) {
            if (!node.isObject() || !node.path("id").isTextual() || node.path("id").asText().isBlank())
                throw new IllegalArgumentException("Plugin entry requires id");
            node.fieldNames().forEachRemaining(key -> { if (!Set.of("id", "enabled", "config").contains(key)) throw new IllegalArgumentException("Unknown plugin field: " + key); });
            if (node.has("enabled") && !node.path("enabled").isBoolean()) throw new IllegalArgumentException("Plugin enabled must be boolean");
            String id = node.path("id").asText();
            if (entries.putIfAbsent(id, new Entry(node.path("enabled").asBoolean(true), node.has("config") ? node.path("config") : JsonNodeFactory.instance.objectNode())) != null)
                throw new IllegalArgumentException("Duplicate configured plugin: " + id);
        }
        return new PluginLoadPlan(entries);
    }
    public boolean enabled(String id) { return !entries.containsKey(id) || entries.get(id).enabled(); }
    public JsonNode config(String id) { return entries.containsKey(id) ? entries.get(id).config() : JsonNodeFactory.instance.objectNode(); }
    public void validate(PluginCatalog catalog) { entries.keySet().forEach(catalog::require); }
}
