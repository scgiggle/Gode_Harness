package com.gode.domain.agent.adapter.port;

import java.util.List;

/** 会话持久能力：写入、恢复、只读历史和删除；调用方不依赖文件路径或存储格式。 */
public interface ISessionRepository extends ISessionLogStore, ISessionHistorySource {
    /** 稳定的历史集合身份，用于区分可重建检索索引的来源。 */
    String identity();
    record SessionSummary(String sessionId, String title, String preview,
            String updatedAt, int messageCount, boolean available) {}
    record HistoryPage(List<SessionSummary> sessions, boolean hasMore, int nextOffset) {
        public HistoryPage { sessions = List.copyOf(sessions); }
    }
    /** 不创建日志、不取得写锁的存在检查。 */
    boolean exists(String sessionId);
    HistoryPage history(int offset, int limit);
    void delete(String sessionId);
}
