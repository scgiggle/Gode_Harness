package com.gode.domain.agent.service.runtime.context.problem;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.context.ProblemContextInput;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.runtime.AgentInput;
import com.gode.domain.agent.service.runtime.session.*;
import java.util.*;

/** 题目快照的会话内日志协议。调用者持有会话锁，计划与提交不能跨越其他日志写入。 */
public final class ProblemContextJournal {
    private static final String PREFIX = "problem-context:";
    private ProblemContextJournal() {}
    public record Decision(String action, String reason) {}

    /** 与 TurnStart 或 InboxSettled 一起提交，防止资料和用户消息只保存一半。 */
    public static List<SessionLog.AppendRequest> inputs(SessionLog session, List<AgentInput> inputs) {
        State state = new State(session);
        List<SessionLog.AppendRequest> batch = new ArrayList<>();
        for (AgentInput input : inputs) {
            var context = input.problemContext();
            if (context == null) {
                batch.add(append(new SessionEventData.UserMessage(input.message())));
                continue;
            }
            String problem = context.problemText(), code = context.codeText();
            String ph = ProblemContextInput.hash(problem), ch = ProblemContextInput.hash(code);
            save(state, batch, ph, problem); save(state, batch, ch, code);
            // 先保留问题，再追加来源为 Context 的资料；资料不会触发 Skill 的 /name 扫描。
            batch.add(append(new SessionEventData.UserMessage(input.message())));
            List<SessionLog.AppendRequest> materialized = new ArrayList<>();
            Decision decision = materialize(state, ph, ch, materialized);
            batch.add(new SessionLog.AppendRequest(new SessionEventData.ProblemContextSelected(
                    input.message().id(), ph, ch, decision.action(), decision.reason()), null));
            batch.addAll(materialized);
            state.selected = new SessionEventData.ProblemContextSelected(input.message().id(), ph, ch,
                    decision.action(), decision.reason());
        }
        return List.copyOf(batch);
    }

    /** 压缩/超限恢复之后重新检查可见内容；完整快照来自本会话日志，不依赖页面缓存。 */
    public static Decision ensureVisible(SessionLog session, CancellationToken cancellation) {
        synchronized (session) {
            cancellation.throwIfCancelled();
            State state = new State(session);
            if (state.selected == null) return new Decision("reused", "not_managed");
            List<SessionLog.AppendRequest> batch = new ArrayList<>();
            Decision decision = materialize(state, state.selected.problemHash(), state.selected.codeHash(), batch);
            cancellation.throwIfCancelled();
            if (!batch.isEmpty()) session.appendBatch(batch);
            // 首个模型请求也展示输入提交阶段的判断，后续步骤只报告当前检查结果。
            return batch.isEmpty() && state.selectionSeq > state.lastUsageSeq
                    ? new Decision(state.selected.action(), state.selected.reason()) : decision;
        }
    }

    private static void save(State state, List<SessionLog.AppendRequest> batch, String hash, String text) {
        if (hash != null && state.saved.putIfAbsent(hash, text) == null)
            batch.add(new SessionLog.AppendRequest(new SessionEventData.ProblemContextSaved(hash, text), null));
    }

    private static Decision materialize(State state, String ph, String ch, List<SessionLog.AppendRequest> batch) {
        String previousProblem = state.selected == null ? null : state.selected.problemHash();
        String previousCode = state.selected == null ? null : state.selected.codeHash();
        boolean switched = state.selected != null && !Objects.equals(previousProblem, ph);
        boolean problemAdded = part(state, "problem", ph, false, false, batch);
        boolean codeAdded = part(state, "code", ch, switched, ph != null, batch);
        if (!problemAdded && !codeAdded) return new Decision("reused", "unchanged");
        boolean same = state.selected != null && Objects.equals(previousProblem, ph) && Objects.equals(previousCode, ch);
        return new Decision(same ? "restored" : "appended", same ? "not_visible"
                : state.selected == null ? "initial" : switched ? "problem_changed" : "code_changed");
    }

    private static boolean part(State state, String kind, String hash, boolean force, boolean requiredEmpty,
                                List<SessionLog.AppendRequest> batch) {
        String key = hash == null ? "none" : hash;
        String producer = PREFIX + kind + ":" + key;
        String text = hash == null ? (kind.equals("problem")
                ? "当前未选择题目，不把历史题目当作当前题目。"
                : "本条消息未附带当前编辑器代码；历史代码仅供参考，不能据此断言编辑器未发生变化。")
                : Objects.requireNonNull(state.saved.get(hash), "Missing persisted problem snapshot");
        String rendered = "<problem-context part=\"" + kind + "\">\n" + text + "\n</problem-context>";
        Message.User visible = state.visible.get(kind);
        // 没有任何此类资料时不额外注入“空资料”，切题时仍需使旧代码失效。
        if (hash == null && visible == null && !force && !requiredEmpty) return false;
        if (!force && visible != null && visible.source().equals(new MessageSource.Context(producer))
                && visible.content().equals(List.of(new TextBlock(rendered)))) return false;
        Message.User message = new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(rendered)),
                new MessageSource.Context(producer));
        batch.add(append(new SessionEventData.UserMessage(message))); state.visible.put(kind, message);
        return true;
    }

    private static SessionLog.AppendRequest append(SessionEventData data) {
        return new SessionLog.AppendRequest(data, new SurfaceOp.Append());
    }

    private static final class State {
        final Map<String, String> saved = new HashMap<>();
        final Map<String, Message.User> visible = new HashMap<>();
        SessionEventData.ProblemContextSelected selected;
        long selectionSeq = -1, lastUsageSeq = -1;
        State(SessionLog session) {
            var events = session.events();
            Set<String> committed = new HashSet<>();
            for (var event : events) {
                if (event.data() instanceof SessionEventData.UserMessage user) committed.add(user.message().id());
                if (event.data() instanceof SessionEventData.ProblemContextSaved value) saved.put(value.hash(), value.text());
                if (event.data() instanceof SessionEventData.ModelUsage) lastUsageSeq = event.seq();
            }
            for (var event : events)
                if (event.data() instanceof SessionEventData.ProblemContextSelected value && committed.contains(value.messageId())) {
                    selected = value; selectionSeq = event.seq();
                }
            for (long seq : SessionSurface.derive(events)) {
                Message message = SessionLog.deriveMessage(events.get(Math.toIntExact(seq)).data());
                if (message instanceof Message.User user && user.source() instanceof MessageSource.Context source)
                    for (String kind : List.of("problem", "code"))
                        if (source.producer().startsWith(PREFIX + kind + ":")) visible.put(kind, user);
            }
        }
    }
}
