package com.gode.domain.agent.model.valobj.llm;

/** 用户保存的模型配置。凭据仅在本机后端使用，不进入会话日志。 */
public record ModelConfiguration(
        String endpoint, String apiKey, String model, int maxTokens,
        int contextWindow, String reasoningEffort, boolean compactionEnabled,
        String maxTokensField, boolean includeUsage, int timeoutSeconds
) {
    @Override public String toString() {
        return "ModelConfiguration[model=" + model + ", apiKey=***]";
    }
}
