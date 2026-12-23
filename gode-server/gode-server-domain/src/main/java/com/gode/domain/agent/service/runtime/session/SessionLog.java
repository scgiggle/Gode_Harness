package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.adapter.port.ISessionLogStore;
import com.gode.domain.agent.model.valobj.llm.ContentBlock;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 一个会话的事件日志，可绑定持久存储。
 *
 * 事件只能追加，模型消息从事件快照中派生。
 */
public final class SessionLog {

    private final String sessionId;

    private final List<SessionEvent> log = new ArrayList<>();

    private final ISessionLogStore store;

    /** 写盘失败后不继续执行或尝试追加，避免把未知的磁盘状态当成成功。 */
    private boolean persistenceFailed;

    public SessionLog(String sessionId) {
        this(sessionId, List.of(), null);
    }

    private SessionLog(
            String sessionId,
            List<SessionEvent> restored,
            ISessionLogStore store
    ) {
        Objects.requireNonNull(sessionId, "sessionId");

        if (sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId must not be blank");
        }

        this.sessionId = sessionId;
        this.store = store;
        for (SessionEvent event : List.copyOf(restored)) {
            if (event.seq() != log.size()) {
                throw new IllegalArgumentException("Session event sequences must be contiguous from zero");
            }
            validateReplacement(log, event);
            log.add(event);
        }
        SessionSurface.derive(log);
    }

    /** 无写盘副作用的重放，保留原事件对象中的序号、时间和操作。 */
    public static SessionLog restore(String sessionId, List<SessionEvent> events) {
        return new SessionLog(sessionId, events, null);
    }

    /** 加载日志后绑定存储；后续提交在写盘成功后才进入内存。 */
    public static SessionLog open(String sessionId, ISessionLogStore store) {
        Objects.requireNonNull(store, "store");
        return new SessionLog(sessionId, store.load(sessionId), store);
    }

    /**
     * 为新会话写入完整历史前缀。保留原序号、时间和 Replace 引用；
     * 先验证整份种子并持久化，再发布到内存，不逐条重新分配序号。
     */
    public synchronized void seed(List<SessionEvent> events) {
        if (!log.isEmpty()) {
            throw new IllegalStateException("Only an empty session can be seeded");
        }
        List<SessionEvent> validated = restore(sessionId, events).events();
        persist(validated);
        log.addAll(validated);
    }

    /** Fork 前缀只是历史资料，不是当前会话待执行的信箱或子任务。 */
    public synchronized int seedLength() {
        for (SessionEvent event : log) {
            if (event.data() instanceof SessionEventData.SubagentForked fork
                    && fork.childSessionId().equals(sessionId)) {
                if (fork.seedLength() > event.seq()) {
                    throw new IllegalStateException("Invalid persisted fork seed boundary");
                }
                return fork.seedLength();
            }
        }
        return 0;
    }

    public String sessionId() {
        return sessionId;
    }

    /**
     * 普通追加：消息默认使用 Append，运行事件不进入可见历史。
     * 序号从 0 开始，由日志统一分配。
     */
    public synchronized SessionEvent append(SessionEventData data) {
        Objects.requireNonNull(data, "data");

        SessionEvent event = new SessionEvent(
                log.size(),
                Instant.now(),
                data
        );

        return appendValidated(event);
    }

    /** 显式指定消息如何进入可见历史，例如用摘要替换旧区域。 */
    public synchronized SessionEvent append(
            SessionEventData data,
            SurfaceOp surfaceOp
    ) {
        Objects.requireNonNull(data, "data");

        SessionEvent event = new SessionEvent(
                log.size(),
                Instant.now(),
                data,
                surfaceOp
        );

        return appendValidated(event);
    }

    /**
     * 一批待写入的数据；消息显式提供 Append/Replace，非消息的操作为 null。
     * 序号和时间仍由 SessionLog 分配。
     */
    public record AppendRequest(SessionEventData data, SurfaceOp surfaceOp) {

        public AppendRequest {
            Objects.requireNonNull(data, "data");
        }
    }

    /**
     * 先在候选日志上验证整批事件，再一次性加入正式日志。
     * 普通校验异常不会产生部分写入或消耗序号；绑定存储时整批作为一次持久提交。
     */
    public synchronized List<SessionEvent> appendBatch(
            List<AppendRequest> requests
    ) {
        List<AppendRequest> batch = List.copyOf(requests);
        List<SessionEvent> candidate = new ArrayList<>(log);
        List<SessionEvent> appended = new ArrayList<>();

        for (AppendRequest request : batch) {
            SessionEvent event = new SessionEvent(
                    candidate.size(),
                    Instant.now(),
                    request.data(),
                    request.surfaceOp()
            );

            validateReplacement(candidate, event);
            candidate.add(event);
            appended.add(event);
        }

        List<SessionEvent> result = List.copyOf(appended);
        persist(result);
        log.addAll(result);
        return result;
    }

    /** 调用方持有当前 SessionLog 的锁。 */
    private SessionEvent appendValidated(SessionEvent event) {
        validateReplacement(log, event);
        persist(List.of(event));
        log.add(event);
        return event;
    }

    private void persist(List<SessionEvent> events) {
        assertWritable();
        if (store == null || events.isEmpty()) {
            return;
        }
        try {
            store.append(sessionId, log.size(), events);
        } catch (RuntimeException failure) {
            persistenceFailed = true;
            throw failure;
        }
    }

    /** 调用外部模型前检查持久化状态，普通压缩失败不能吞掉写盘失败。 */
    public synchronized void assertWritable() {
        if (persistenceFailed) {
            throw new IllegalStateException("Session persistence failed; reopen the session before continuing");
        }
    }

    /** 验证成功前不修改传入的日志。 */
    private static void validateReplacement(
            List<SessionEvent> events,
            SessionEvent event
    ) {
        if (event.surfaceOp() instanceof SurfaceOp.Replace replace) {
            List<SessionEvent> snapshot = List.copyOf(events);

            List<SessionEvent> candidate = new ArrayList<>(snapshot);
            candidate.add(event);

            // 1. 检查替换端点是否可见，以及位置顺序是否合法。
            SessionSurface.derive(candidate);

            // 单结果裁剪不删除调用组；只允许有相邻裁剪记录的内容缩短。
            if (!snapshot.isEmpty()
                    && snapshot.get(snapshot.size() - 1).data()
                    instanceof SessionEventData.CompactionPrune prune) {
                validateToolResultPrune(snapshot, event, replace, prune);
                return;
            }

            // 2. 根据替换前的历史，计算工具配对边界。
            ToolPairingBalance balance =
                    ToolPairingBalance.from(snapshot);

            // 3. 区域开始前不能有跨越边界的工具调用。
            if (!balance.balancedBefore(replace.startSeq())) {
                throw new IllegalArgumentException(
                        "Replacement starts inside an open tool-call group"
                );
            }

            // 4. 区域结束后不能有尚未返回结果的工具调用。
            if (!balance.balancedAfter(replace.endSeq())) {
                throw new IllegalArgumentException(
                        "Replacement ends inside an open tool-call group"
                );
            }
        }
    }

    /** 工具裁剪保持结果身份、调用关联、轮次位置及所有非文本内容不变。 */
    private static void validateToolResultPrune(
            List<SessionEvent> snapshot,
            SessionEvent event,
            SurfaceOp.Replace replace,
            SessionEventData.CompactionPrune prune
    ) {
        if (replace.startSeq() != replace.endSeq()
                || replace.startSeq() != prune.range().startSeq()
                || !(snapshot.get(Math.toIntExact(replace.startSeq())).data()
                instanceof SessionEventData.ToolResult original)
                || !(event.data() instanceof SessionEventData.ToolResult replacement)) {
            throw new IllegalArgumentException(
                    "Pruning must replace its cited tool-result event only"
            );
        }

        Message.ToolResult before = original.message();
        Message.ToolResult after = replacement.message();
        if (original.turn() != replacement.turn()
                || original.step() != replacement.step()
                || !before.id().equals(after.id())
                || !before.source().equals(after.source())
                || !before.toolCallId().equals(after.toolCallId())
                || before.isError() != after.isError()
                || !nonTextBlocks(before).equals(nonTextBlocks(after))
                || textChars(after) >= textChars(before)) {
            throw new IllegalArgumentException(
                    "Pruning may only shorten text while preserving tool-result metadata"
            );
        }
    }

    private static List<ContentBlock> nonTextBlocks(Message message) {
        return message.content().stream()
                .filter(block -> !(block instanceof TextBlock))
                .toList();
    }

    private static long textChars(Message message) {
        long total = 0;
        for (ContentBlock block : message.content()) {
            if (block instanceof TextBlock text) {
                total = Math.addExact(total,
                        text.text().codePointCount(0, text.text().length()));
            }
        }
        return total;
    }

    /** 返回调用时刻的只读事件快照。 */
    public synchronized List<SessionEvent> events() {
        return List.copyOf(log);
    }

    /** 当前事件数量。 */
    public synchronized int size() {
        return log.size();
    }

    /**
     * 从同一份事件快照中，先计算可见目录，再派生模型消息。
     * 运行边界和单独的工具调用事件不产生额外消息。
     */
    public List<Message> deriveMessages() {
        List<SessionEvent> snapshot = events();
        List<Long> visibleSeqs = SessionSurface.derive(snapshot);
        List<Message> messages = new ArrayList<>();

        for (long seq : visibleSeqs) {
            // 当前日志序号从 0 连续分配，因此 seq 对应快照下标。
            SessionEvent event = snapshot.get(Math.toIntExact(seq));
            Message message = deriveMessage(event.data());

            if (message != null) {
                messages.add(message);
            }
        }

        return List.copyOf(messages);
    }

    /**
     * 将一条事件的数据转换为模型消息。
     * 不产生消息的事件返回 null。
     * 此方法不读取或修改日志，供消息构造和 Token 计量复用。
     */
    public static Message deriveMessage(SessionEventData data) {
        if (data instanceof SessionEventData.SystemMessage event) {
            return nonEmpty(event.message());
        }

        if (data instanceof SessionEventData.DeveloperMessage event) {
            return nonEmpty(event.message());
        }

        if (data instanceof SessionEventData.UserMessage event) {
            return event.message();
        }

        if (data instanceof SessionEventData.AssistantMessage event) {
            return nonEmpty(event.message());
        }

        if (data instanceof SessionEventData.ToolResult event) {
            return event.message();
        }

        // TurnStart、TurnEnd、StepStart、StepEnd、ToolCall、压缩生命周期事件
        // 只记录运行事实，不额外产生模型消息。
        return null;
    }

    /**
     * 空的系统、开发者和助手消息保留在日志中，
     * 但不加入模型历史。
     */
    private static Message nonEmpty(Message message) {
        return message.content().isEmpty() ? null : message;
    }
}
