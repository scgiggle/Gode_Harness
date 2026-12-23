package com.gode.desktop.plugin;

import com.fasterxml.jackson.databind.*;
import com.gode.desktop.WorkbenchPaths;
import com.gode.domain.agent.service.runtime.plugin.load.*;
import com.gode.domain.agent.service.runtime.subagent.*;
import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.service.runtime.session.SessionRuntimeRegistry;
import java.nio.file.*;
import java.util.*;

/** File IO stays in the application assembly; execution and selection contracts stay in domain. */
public final class HarnessPluginSettings {
    private HarnessPluginSettings() {}
    public static PluginLoadPlan read(ObjectMapper json, String configuredPath) throws java.io.IOException {
        Path path = configuredPath == null || configuredPath.isBlank()
                ? WorkbenchPaths.dataRoot(System.getenv()).resolve("config/harness-plugins.json") : Path.of(configuredPath);
        if (!Files.exists(path)) {
            if (configuredPath != null && !configuredPath.isBlank()) throw new IllegalArgumentException("Plugin configuration does not exist: " + path);
            return PluginLoadPlan.empty();
        }
        if (Files.size(path) > 131072) throw new IllegalArgumentException("Plugin configuration exceeds 128 KB");
        var reader = json.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        System.out.println("[plugins] configuration=" + path.toAbsolutePath());
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(131073);
            if (bytes.length > 131072) throw new IllegalArgumentException("Plugin configuration exceeds 128 KB");
            return PluginLoadPlan.parse(reader.readTree(bytes));
        }
    }
    public static void noConfig(JsonNode config) {
        if (!config.isObject() || !config.isEmpty()) throw new IllegalArgumentException("This plugin has no inline configuration");
    }
    public static SubagentService subagents(JsonNode config, AgentRegistry agents, ISessionRepository store,
            SessionRuntimeRegistry sessions, ObjectMapper json, IToolApprovalPort approvals) {
        config.fieldNames().forEachRemaining(key -> { if (!Set.of("maxDepth", "maxConcurrent", "maxTasks", "timeoutMs", "profiles").contains(key))
            throw new IllegalArgumentException("Unknown subagent setting: " + key); });
        List<SubagentProfile> profiles = SubagentProfile.defaults();
        if (config.has("profiles")) {
            if (!config.path("profiles").isArray() || config.path("profiles").size() > 16) throw new IllegalArgumentException("Invalid child profiles");
            profiles = new ArrayList<>();
            for (var node : config.path("profiles")) {
                if (!node.isObject() || !node.path("id").isTextual() || !node.path("prompt").isTextual() || !node.path("tools").isArray())
                    throw new IllegalArgumentException("Each profile requires id, prompt, tools");
                node.fieldNames().forEachRemaining(key -> { if (!Set.of("id", "prompt", "tools", "maxSteps").contains(key)) throw new IllegalArgumentException("Unknown profile setting: " + key); });
                Set<String> tools = new LinkedHashSet<>();
                for (var tool : node.path("tools")) if (!tool.isTextual() || tool.asText().isBlank() || !tools.add(tool.asText()))
                    throw new IllegalArgumentException("Invalid or duplicate child tool name");
                if (node.path("prompt").asText().length() > 16000) throw new IllegalArgumentException("Child prompt is too long");
                profiles.add(new SubagentProfile(node.path("id").asText(), node.path("prompt").asText(), tools, number(node, "maxSteps", 12)));
            }
        }
        return new SubagentService(agents, store, sessions, json, approvals, profiles,
                number(config, "maxDepth", 1), number(config, "maxConcurrent", 3), number(config, "maxTasks", 32), number(config, "timeoutMs", 180000));
    }
    private static int number(JsonNode config, String field, int fallback) {
        if (!config.has(field)) return fallback;
        if (!config.path(field).isIntegralNumber() || !config.path(field).canConvertToInt()) throw new IllegalArgumentException("Expected integer: " + field);
        return config.path(field).intValue();
    }
}
