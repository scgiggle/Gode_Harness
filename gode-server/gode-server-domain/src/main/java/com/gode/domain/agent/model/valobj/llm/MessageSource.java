package com.gode.domain.agent.model.valobj.llm;

import java.util.Objects;

/**
 * 消息在系统内部的来源。
 */
public sealed interface MessageSource
        permits MessageSource.User,
                MessageSource.Model,
                MessageSource.Tool,
                MessageSource.SystemPrompt,
                MessageSource.Context {

    String kind();

    /** 用户直接输入。 */
    record User() implements MessageSource {

        @Override
        public String kind() {
            return "user";
        }
    }

    /** 模型生成。 */
    record Model(String provider, String model) implements MessageSource {

        public Model {
            requireText(provider, "provider");
            requireText(model, "model");
        }

        @Override
        public String kind() {
            return "model";
        }
    }

    /** 工具执行产生。 */
    record Tool(String name) implements MessageSource {

        public Tool {
            requireText(name, "name");
        }

        @Override
        public String kind() {
            return "tool";
        }
    }

    /** 系统提示词构造器产生。 */
    record SystemPrompt() implements MessageSource {

        @Override
        public String kind() {
            return "system-prompt";
        }
    }

    /** 上下文组件产生，例如题目上下文、长期记忆。 */
    record Context(String producer) implements MessageSource {

        public Context {
            requireText(producer, "producer");
        }

        @Override
        public String kind() {
            return "context";
        }
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);

        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
