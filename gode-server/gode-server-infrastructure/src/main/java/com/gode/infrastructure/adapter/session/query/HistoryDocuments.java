package com.gode.infrastructure.adapter.session.query;

import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import java.util.List;
import java.util.stream.Collectors;

/** 从原始事件提取业务文本；不派生 surface，因此被压缩遮蔽的旧原文仍可检索。 */
final class HistoryDocuments {
    private HistoryDocuments() {}

    static String title(List<SessionEvent> events) {
        for (var event : events) {
            if (event.data() instanceof SessionEventData.UserMessage user
                    && user.message().source() instanceof MessageSource.User) {
                String text = text(user.message());
                if (!text.isBlank()) return HistorySearchText.compact(text, 48);
            }
        }
        return "新对话";
    }

    static String content(SessionEvent event) {
        var data = event.data();
        if (data instanceof SessionEventData.UserMessage user) {
            // 自动 Skill 目录、检索提示等固定指令不污染历史搜索。
            if (user.message().source() instanceof MessageSource.Context context
                    && (context.producer().startsWith("skill-") || context.producer().equals("session-history"))) return "";
            return text(user.message());
        }
        if (data instanceof SessionEventData.AssistantMessage assistant) return text(assistant.message());
        if (data instanceof SessionEventData.ToolCall call) return call.call().name() + "\n" + call.call().arguments();
        if (data instanceof SessionEventData.ToolResult result) return result.message().source().name() + "\n" + text(result.message());
        if (data instanceof SessionEventData.TodoWrite todo) return todo.todos().toString();
        return "";
    }

    private static String text(Message message) {
        return message.content().stream().filter(TextBlock.class::isInstance).map(TextBlock.class::cast)
                .map(TextBlock::text).collect(Collectors.joining("\n"));
    }
}
