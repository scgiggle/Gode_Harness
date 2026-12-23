package com.gode.domain.agent.service.runtime.task;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.task.TodoItem;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.service.runtime.session.*;
import java.util.*;

/** 持久化整份清单，界面投影始终以日志中最后一次写入为准。 */
public final class SessionTaskService {
    private final SessionRuntimeRegistry sessions;
    public SessionTaskService(SessionRuntimeRegistry sessions) { this.sessions = Objects.requireNonNull(sessions); }

    public List<TodoItem> update(String sessionId, List<TodoItem> todos, CancellationToken cancellation) {
        var snapshot = TodoItem.snapshot(todos);
        var binding = sessions.require(sessionId);
        cancellation.throwIfCancelled();
        var event = binding.session().append(new SessionEventData.TodoWrite(snapshot));
        binding.events().accept(event);
        return snapshot;
    }

    public static List<TodoItem> read(SessionLog session) {
        var events = session.events();
        for (int i = events.size() - 1; i >= 0; i--)
            if (events.get(i).data() instanceof SessionEventData.TodoWrite write) return write.todos();
        return List.of();
    }
}
