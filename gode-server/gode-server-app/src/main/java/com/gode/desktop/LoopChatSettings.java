package com.gode.desktop;

import com.gode.domain.agent.model.valobj.context.AutomaticCompactionOptions;
import com.gode.domain.agent.model.valobj.context.CompactionBudget;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.model.valobj.llm.LlmConnectionOptions;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 解析后端运行参数；已保存的模型配置在装配时优先于环境变量。 */
public record LoopChatSettings(
        LlmConnectionOptions connection, AgentOptions loop,
        AutomaticCompactionOptions compaction, String maxTokensField,
        boolean includeUsage, boolean replayReasoning, boolean assumeMissingCacheZero,
        Path sessionRoot, int port, String token
) {
    public static LoopChatSettings fromEnvironment(Map<String, String> env) {
        URI endpoint;
        try { endpoint = URI.create(env.getOrDefault("GODE_LLM_ENDPOINT", "http://127.0.0.1/v1/chat/completions")); }
        catch (IllegalArgumentException failure) { throw new IllegalArgumentException("请设置合法的 GODE_LLM_ENDPOINT"); }
        boolean configured = !env.getOrDefault("GODE_LLM_ENDPOINT", "").isBlank()
                && !env.getOrDefault("GODE_LLM_API_KEY", "").isBlank()
                && !env.getOrDefault("GODE_LLM_MODEL", "").isBlank();
        var connection = configured ? new LlmConnectionOptions(endpoint, required(env, "GODE_LLM_API_KEY"),
                Duration.ofSeconds(number(env, "GODE_LLM_CONNECT_TIMEOUT_SECONDS", 10, 1)),
                Duration.ofSeconds(number(env, "GODE_LLM_HEADERS_TIMEOUT_SECONDS", 60, 1)),
                Duration.ofSeconds(number(env, "GODE_LLM_IDLE_TIMEOUT_SECONDS", 60, 1))) : null;
        var loop = new AgentOptions(env.getOrDefault("GODE_LLM_PROVIDER", "chatcompletions"), configured ? required(env, "GODE_LLM_MODEL") : "未配置模型",
                env.get("GODE_LLM_REASONING_EFFORT"), null,
                number(env, "GODE_LLM_MAX_TOKENS", 2048, 1), List.of(),
                number(env, "GODE_LOOP_MAX_STEPS", 12, 1),
                number(env, "GODE_TOOL_MAX_PARALLEL", 4, 1));
        AutomaticCompactionOptions compaction = null;
        if (flag(env, "GODE_COMPACTION_ENABLED", true)) {
            int window = number(env, "GODE_COMPACTION_CONTEXT_WINDOW", 128000, 1);
            int summary = number(env, "GODE_COMPACTION_SUMMARY_MAX_TOKENS", 2048, 1);
            double ratio;
            try { ratio = Double.parseDouble(env.getOrDefault("GODE_COMPACTION_THRESHOLD_RATIO", "0.8")); }
            catch (NumberFormatException failure) { throw new IllegalArgumentException("GODE_COMPACTION_THRESHOLD_RATIO 配置错误"); }
            compaction = new AutomaticCompactionOptions(new CompactionBudget(window, Math.max(summary, loop.maxTokens()),
                    number(env, "GODE_COMPACTION_HEADROOM_TOKENS", 4096, 0), ratio,
                    number(env, "GODE_COMPACTION_RETAIN_TOKENS", 8192, 0)), summary);
        }
        int port = number(env, "GODE_CHAT_PORT", 8093, 0);
        if (port > 65535 || (port < 1024 && !(port == 0 && "true".equals(env.get("GODE_DESKTOP_MANAGED")))))
            throw new IllegalArgumentException("GODE_CHAT_PORT 配置错误");
        String token = env.getOrDefault("GODE_CHAT_TOKEN", UUID.randomUUID().toString().replace("-", ""));
        if (!token.matches("[a-zA-Z0-9_-]{32,128}")) throw new IllegalArgumentException("GODE_CHAT_TOKEN 格式错误");
        return new LoopChatSettings(connection, loop, compaction,
                env.getOrDefault("GODE_LLM_MAX_TOKENS_FIELD", "max_tokens"),
                flag(env, "GODE_LLM_INCLUDE_USAGE", true), flag(env, "GODE_LLM_REPLAY_REASONING", false),
                flag(env, "GODE_LLM_ASSUME_MISSING_CACHE_ZERO", true),
                WorkbenchPaths.dataDirectory(env, "GODE_SESSION_ROOT", "sessions"), port, token);
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请设置 " + name);
        return value;
    }

    private static int number(Map<String, String> env, String name, int fallback, int min) {
        try {
            int value = Integer.parseInt(env.getOrDefault(name, Integer.toString(fallback)));
            if (value >= min) return value;
        } catch (NumberFormatException failure) { /* 下方仅报告配置名。 */ }
        throw new IllegalArgumentException(name + " 配置错误");
    }

    private static boolean flag(Map<String, String> env, String name, boolean fallback) {
        String value = env.getOrDefault(name, Boolean.toString(fallback));
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new IllegalArgumentException(name + " 只能为 true 或 false");
    }
}
