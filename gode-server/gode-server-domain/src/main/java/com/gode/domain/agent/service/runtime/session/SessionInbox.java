package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.session.*;
import java.util.*;
import com.gode.domain.agent.model.valobj.runtime.AgentInput;
import com.gode.domain.agent.service.runtime.context.problem.ProblemContextJournal;

/** 下一步信箱：先持久化排队事实，领取消息与提交上下文在一个日志批次中完成。 */
public final class SessionInbox {
    private final SessionLog session;
    private final Map<String, AgentInput> pending = new LinkedHashMap<>();
    private final Set<String> seen = new HashSet<>();
    public SessionInbox(SessionLog session) {
        this.session = Objects.requireNonNull(session);
        int seedLength = session.seedLength();
        for (var event : session.events()) {
            if (event.seq() < seedLength) continue;
            if (event.data() instanceof SessionEventData.InboxQueued queued) {
                if (!seen.add(queued.message().id())) throw new IllegalStateException("Duplicate inbox message id");
                pending.put(queued.message().id(), new AgentInput(queued.message()));
            } else if (event.data() instanceof SessionEventData.InboxContextQueued queued) {
                String id = queued.input().message().id();
                if (!seen.add(id)) throw new IllegalStateException("Duplicate inbox message id");
                pending.put(id, queued.input());
            } else if (event.data() instanceof SessionEventData.InboxSettled settled) pending.remove(settled.messageId());
        }
    }
    public synchronized void append(Message.User message) {
        append(new AgentInput(message));
    }
    public synchronized void append(AgentInput input) {
        Objects.requireNonNull(input);
        Message.User message = input.message();
        if (pending.size() >= 16) throw new IllegalStateException("补充消息过多，请等待下一步读取");
        if (seen.contains(message.id())) throw new IllegalArgumentException("消息已发送，请勿重复发送");
        session.append(input.problemContext() == null ? new SessionEventData.InboxQueued(message)
                : new SessionEventData.InboxContextQueued(input));
        pending.put(message.id(), input); seen.add(message.id());
    }
    public synchronized boolean hasPending() { return !pending.isEmpty(); }
    public synchronized List<Message.User> claim() {
        var inputs = List.copyOf(pending.values());
        synchronized (session) {
            var batch = new ArrayList<>(ProblemContextJournal.inputs(session, inputs));
            for (var input : inputs) batch.add(new SessionLog.AppendRequest(
                    new SessionEventData.InboxSettled(input.message().id(), true), null));
            session.appendBatch(batch);
        }
        pending.clear();
        return inputs.stream().map(AgentInput::message).toList();
    }
    public synchronized void clear() {
        session.appendBatch(pending.keySet().stream().map(id -> new SessionLog.AppendRequest(
                new SessionEventData.InboxSettled(id, false), null)).toList());
        pending.clear();
    }
}
