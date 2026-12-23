package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.session.SessionEvent;
import java.util.List;

/** 只读历史观察，不创建会话、取得写锁或执行中断恢复。revision 仅用于派生索引失效判断。 */
public interface ISessionHistorySource {
    record Revision(String sessionId, String revision) {}
    record Snapshot(Revision revision, List<SessionEvent> events) {
        public Snapshot { events = List.copyOf(events); }
    }

    List<Revision> listHistory(CancellationToken cancellation);
    Snapshot readHistory(Revision expected, CancellationToken cancellation);
}
