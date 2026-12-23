package com.gode.desktop.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.ILlmRuntimeFactory;
import com.gode.desktop.LoopChatSettings;
import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.adapter.port.IModelConfigurationStore;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.llm.LlmStreamSubscriber;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** 桌面模型配置用例：草稿探测不落盘，保存后供下一轮会话使用。 */
public final class ModelConfigurationService {
    public record Candidate(ModelConfiguration profile, LoopChatSettings settings, ILlmRuntimePort runtime) {
        @Override public String toString() { return "ModelCandidate[credentials=***]"; }
    }
    private final Map<String, String> environment;
    private final IModelConfigurationStore store;
    private final ILlmRuntimeFactory modelFactory;
    private volatile Candidate current;
    private volatile boolean saved;

    public ModelConfigurationService(Map<String, String> environment, IModelConfigurationStore store,
            ILlmRuntimeFactory modelFactory) throws IOException {
        var configured = new HashMap<>(environment);
        configured.put("GODE_LLM_PROVIDER", modelFactory.provider());
        this.environment = Map.copyOf(configured);
        environment = this.environment;
        this.store = store;
        this.modelFactory = Objects.requireNonNull(modelFactory);
        var loaded = store.load();
        if (loaded.isPresent()) {
            try { current = build(loaded.get()); }
            catch (RuntimeException invalid) { throw new IOException("本地模型配置无效，请检查 config/model.json"); }
            saved = true;
        } else {
            var settings = LoopChatSettings.fromEnvironment(environment);
            ModelConfiguration profile = new ModelConfiguration(environment.getOrDefault("GODE_LLM_ENDPOINT", ""),
                    environment.getOrDefault("GODE_LLM_API_KEY", ""), environment.getOrDefault("GODE_LLM_MODEL", ""),
                    settings.loop().maxTokens(), Integer.parseInt(environment.getOrDefault("GODE_COMPACTION_CONTEXT_WINDOW", "128000")),
                    Objects.toString(settings.loop().reasoningEffort(), ""), settings.compaction() != null,
                    settings.maxTokensField(), settings.includeUsage(),
                    Integer.parseInt(environment.getOrDefault("GODE_LLM_HEADERS_TIMEOUT_SECONDS", "60")));
            current = new Candidate(profile, settings, runtime(settings));
        }
    }
    public Candidate current() { return current; }

    /** 响应只包含是否配置凭据，永不回传 Key。 */
    public Map<String, Object> view() {
        var candidate = current;
        var p = candidate.profile();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("endpoint", p.endpoint()); view.put("model", p.model());
        view.put("hasApiKey", !p.apiKey().isBlank()); view.put("configured", candidate.settings().connection() != null);
        view.put("maxTokens", p.maxTokens()); view.put("contextWindow", p.contextWindow());
        view.put("reasoningEffort", p.reasoningEffort()); view.put("compactionEnabled", p.compactionEnabled());
        view.put("maxTokensField", p.maxTokensField()); view.put("includeUsage", p.includeUsage());
        view.put("timeoutSeconds", p.timeoutSeconds()); view.put("source", saved ? "local" : "environment");
        return view;
    }

    public Candidate prepare(JsonNode draft, boolean requireModel) {
        String endpoint = normalize(text(draft, "endpoint", 2048));
        String key = text(draft, "apiKey", 8192);
        var existing = current.profile();
        if (key.isBlank() && !existing.apiKey().isBlank() && !existing.endpoint().isBlank()
                && endpoint.equals(normalize(existing.endpoint()))) key = existing.apiKey();
        if (key.isBlank()) throw new IllegalArgumentException("请输入 API Key；更换地址时需要重新填写");
        if (key.startsWith("Bearer ")) throw new IllegalArgumentException("API Key 请填写原始密钥，不包含 Bearer 前缀");
        String model = text(draft, "model", 200);
        if (model.isBlank() && requireModel) throw new IllegalArgumentException("请输入或选择模型");
        var p = new ModelConfiguration(endpoint, key, model.isBlank() ? "model-list" : model,
                integer(draft, "maxTokens", 2048, 1, 2000000), integer(draft, "contextWindow", 128000, 1024, 10000000),
                text(draft, "reasoningEffort", 40), flag(draft, "compactionEnabled", true),
                draft.has("maxTokensField") ? text(draft, "maxTokensField", 40) : "max_tokens",
                flag(draft, "includeUsage", true), integer(draft, "timeoutSeconds", 60, 5, 600));
        try { return build(p); }
        catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("配置无效，请检查地址、Key、输出上限及上下文窗口大小");
        }
    }

    private Candidate build(ModelConfiguration p) {
        // 同样校验从磁盘载入的数据。
        String endpoint = normalize(p.endpoint());
        if (p.model() == null || p.model().isBlank() || p.maxTokens() < 1 || p.contextWindow() < 1024
                || p.timeoutSeconds() < 5 || p.timeoutSeconds() > 600
                || !List.of("max_tokens", "max_completion_tokens").contains(p.maxTokensField()))
            throw new IllegalArgumentException("模型配置无效");
        Map<String, String> env = new HashMap<>(environment);
        env.put("GODE_LLM_ENDPOINT", endpoint); env.put("GODE_LLM_API_KEY", p.apiKey()); env.put("GODE_LLM_MODEL", p.model());
        env.put("GODE_LLM_MAX_TOKENS", Integer.toString(p.maxTokens()));
        if (p.reasoningEffort() == null || p.reasoningEffort().isBlank()) env.remove("GODE_LLM_REASONING_EFFORT");
        else env.put("GODE_LLM_REASONING_EFFORT", p.reasoningEffort());
        env.put("GODE_COMPACTION_CONTEXT_WINDOW", Integer.toString(p.contextWindow()));
        env.put("GODE_COMPACTION_ENABLED", Boolean.toString(p.compactionEnabled()));
        env.put("GODE_LLM_MAX_TOKENS_FIELD", p.maxTokensField());
        env.put("GODE_LLM_INCLUDE_USAGE", Boolean.toString(p.includeUsage()));
        env.put("GODE_LLM_HEADERS_TIMEOUT_SECONDS", Integer.toString(p.timeoutSeconds()));
        env.put("GODE_LLM_IDLE_TIMEOUT_SECONDS", Integer.toString(p.timeoutSeconds()));
        var settings = LoopChatSettings.fromEnvironment(env);
        return new Candidate(p, settings, runtime(settings));
    }
    private ILlmRuntimePort runtime(LoopChatSettings settings) {
        if (settings.connection() == null) return (request, cancellation) -> subscriber -> {
            subscriber.onSubscribe(new Flow.Subscription() { public void request(long n) {} public void cancel() {} });
            subscriber.onError(new IllegalStateException("请先在工作台设置中配置模型"));
        };
        return modelFactory.create(runtimeOptions(settings));
    }
    /** 调用方在会话锁内提交；磁盘写入成功后才改变运行配置。 */
    public void commit(Candidate candidate) throws IOException {
        store.save(candidate.profile()); current = candidate; saved = true;
    }

    private LlmRuntimeOptions runtimeOptions(LoopChatSettings settings) {
        return new LlmRuntimeOptions(settings.connection(), settings.maxTokensField(), settings.includeUsage(),
                settings.replayReasoning(), settings.assumeMissingCacheZero());
    }

    public Map<String, Object> models(JsonNode draft) throws Exception {
        var candidate = prepare(draft, false);
        return Map.of("models", modelFactory.models(runtimeOptions(candidate.settings())));
    }

    public Map<String, Object> test(JsonNode draft) throws Exception {
        var c = prepare(draft, true);
        var cancellation = new CancellationSource();
        long start = System.nanoTime();
        // 使用实际聊天适配器验证流式协议，独立请求不写会话日志、不调用工具。
        var subscriber = new LlmStreamSubscriber(cancellation.token());
        var request = new GenerateOptions(c.settings().loop().provider(), c.profile().model(), c.settings().loop().reasoningEffort(),
                List.of(new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock("Reply only OK.")), new MessageSource.User())),
                List.of(), null, Math.min(c.profile().maxTokens(), 128), List.of(), null);
        try {
            subscriber.subscribeTo(c.runtime().stream(request, cancellation.token()));
            var result = subscriber.result().toCompletableFuture().get(30, TimeUnit.SECONDS);
            if (result.finish() instanceof FinishReason.Error error)
                throw new IllegalArgumentException(error.failure().status() == null
                        ? "模型请求失败，请检查地址、模型和流式协议支持" : httpError(error.failure().status(), false));
            if (result.finish() instanceof FinishReason.Aborted) throw new IllegalArgumentException("模型测试已中断，请重试");
            return Map.of("ok", true, "model", c.profile().model(), "latencyMs", (System.nanoTime() - start) / 1000000);
        } finally { cancellation.cancel(); }
    }
    private static String httpError(int status, boolean listing) {
        return switch (status) {
            case 401, 403 -> "认证失败（HTTP " + status + "），请检查 API Key 和访问权限";
            case 404 -> listing ? "服务不提供模型列表，请手动填写模型名后测试连接" : "聊天地址或模型不存在（HTTP 404）";
            case 400 -> "请求被拒绝（HTTP 400），请检查模型名称、输出参数和思考强度";
            case 429 -> "请求限流或额度不足（HTTP 429），请稍后重试";
            default -> "模型服务返回 HTTP " + status + "，请检查服务状态与配置";
        };
    }
    private String normalize(String input) { return modelFactory.normalizeEndpoint(input); }
    private static String text(JsonNode node, String key, int max) {
        if (!node.has(key)) return "";
        JsonNode value = node.get(key);
        if (!value.isTextual() || value.textValue().length() > max || value.textValue().chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(key + " 格式无效");
        return value.textValue().trim();
    }
    private static int integer(JsonNode node, String key, int fallback, int min, int max) {
        if (!node.has(key)) return fallback;
        var v = node.get(key);
        if (!v.isIntegralNumber() || !v.canConvertToInt() || v.intValue() < min || v.intValue() > max)
            throw new IllegalArgumentException(key + " 数值无效");
        return v.intValue();
    }
    private static boolean flag(JsonNode node, String key, boolean fallback) {
        if (!node.has(key)) return fallback;
        if (!node.get(key).isBoolean()) throw new IllegalArgumentException(key + " 格式无效");
        return node.get(key).booleanValue();
    }
}
