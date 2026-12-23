package com.gode.domain.agent.adapter.port;

import java.util.List;

/** 单个桌面数据根下的历史检索；调用方身份必须来自工具执行上下文。 */
public interface ISessionHistoryQuery extends AutoCloseable {
    record Hit(String sessionId, String title, long seq, String type, String time, String excerpt) {}
    record SearchResult(List<Hit> hits, boolean hasMore, int unreadableSessions) {
        public SearchResult { hits = List.copyOf(hits); }
    }
    record EventRead(String sessionId, String title, String eventJson) {}

    SearchResult search(String callerSessionId, String query, CancellationToken cancellation);
    EventRead readEvent(String callerSessionId, String targetSessionId, long seq, CancellationToken cancellation);
    @Override void close();
}
