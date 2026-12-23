package com.gode.domain.agent.service.runtime.subagent;

import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import java.util.List;

/** 对应 DSH completedTurnPrefix：只截取一次，不包含当前正在执行的轮次。 */
final class ForkSessionSeed {
    private ForkSessionSeed() {}

    static List<SessionEvent> capture(SessionLog parent) {
        List<SessionEvent> events = parent.events();
        for (int i = events.size() - 1; i >= 0; i--) {
            if (events.get(i).data() instanceof SessionEventData.TurnEnd) {
                return List.copyOf(events.subList(0, i + 1));
            }
        }
        return List.of();
    }
}
