package com.gode.domain.agent.adapter.port;

/** 超长工具正文的恢复存储；归属来自可信调用上下文，读取不能跨会话。 */
public interface IToolOutputStore {
    record Reference(String outputId, long characters, long bytes) {}
    record Page(String outputId, long offset, long nextOffset, long totalCharacters, boolean hasMore, String text) {}

    Reference saveText(String sessionId, String toolName, String callId, String text);
    Page readText(String sessionId, String outputId, long offset, int limit);
    void deleteSession(String sessionId);
}
