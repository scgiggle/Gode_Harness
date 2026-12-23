package com.gode.domain.learning.coach.adapter.port;

/** 独立的只读模型调用，不进入聊天会话，不携带工具。 */
@FunctionalInterface
public interface ILearningTextModel {
    String generate(String instruction, String evidence, int maxTokens);
    /** 短建议不需要沿用正式分析的高思考强度，默认保留其他适配器的兼容性。 */
    default String generateQuick(String instruction, String evidence, int maxTokens) {
        return generate(instruction, evidence, maxTokens);
    }
}
