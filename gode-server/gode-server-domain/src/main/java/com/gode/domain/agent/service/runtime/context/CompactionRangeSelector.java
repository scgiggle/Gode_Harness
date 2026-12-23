package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.TokenMeasurement;
import com.gode.domain.agent.model.valobj.context.TokenSurfaceNode;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.session.SessionSurface;
import com.gode.domain.agent.service.runtime.session.ToolPairingBalance;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 选择旧历史区域，保留近期尾部并避免拆散工具调用组。
 */
public final class CompactionRangeSelector {

    /**
     * 从计量结果所属会话的当前快照中选择区域，不修改日志。
     * 此方法不检查触发阈值；保留预算为 0 时仍保留最后一个可见节点。
     *
     * @param session      计量结果所属的会话
     * @param measurement 该会话当前版本的 Token 计量结果
     * @param retainTokens 近期尾部的保留预算
     * @return 安全的旧历史区域；不存在时为空
     */
    public Optional<CompactionRange> select(
            SessionLog session,
            TokenMeasurement measurement,
            long retainTokens
    ) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(measurement, "measurement");

        if (retainTokens < 0) {
            throw new IllegalArgumentException(
                    "retainTokens must not be negative"
            );
        }

        List<SessionEvent> snapshot = session.events();

        // 计量之后发生过追加，需要重新计量。
        if (measurement.logRevision() != snapshot.size()) {
            throw new IllegalStateException(
                    "Token measurement is stale"
            );
        }

        List<Long> visibleSeqs = SessionSurface.derive(snapshot);
        List<TokenSurfaceNode> nodes = measurement.nodes();

        // 保证计量节点与当前可见目录一一对应。
        if (visibleSeqs.size() != nodes.size()) {
            throw new IllegalStateException(
                    "Token measurement does not match the surface"
            );
        }

        for (int i = 0; i < nodes.size(); i++) {
            if (visibleSeqs.get(i).longValue() != nodes.get(i).seq()) {
                throw new IllegalStateException(
                        "Token measurement does not match the surface"
                );
            }
        }

        if (nodes.isEmpty()) {
            return Optional.empty();
        }

        SessionEvent head = snapshot.get(
                Math.toIntExact(visibleSeqs.get(0))
        );

        // 只保护位于可见历史首位的系统消息。
        int firstIndex =
                head.data() instanceof SessionEventData.SystemMessage
                        ? 1
                        : 0;

        long accumulated = 0;
        int keepFromIndex = nodes.size();

        // 从后往前，找到需要原样保留的近期尾部。
        for (int i = nodes.size() - 1; i >= 0; i--) {
            accumulated = Math.addExact(
                    accumulated,
                    nodes.get(i).tokens()
            );

            keepFromIndex = i;

            if (accumulated >= retainTokens) {
                break;
            }
        }

        // 资料拆分为独立 Context 消息后，不能只保留最后一份代码而摘要掉对应问题。
        // 仅保护最新已提交的结构化输入；普通旧日志维持原选区规则。
        boolean managed = snapshot.stream().anyMatch(e -> e.data() instanceof SessionEventData.ProblemContextSelected);
        if (managed) {
            long currentInputSeq = -1;
            boolean firstInput = false;
            for (var event : snapshot) {
                if (event.data() instanceof SessionEventData.TurnStart) firstInput = true;
                else if (event.data() instanceof SessionEventData.UserMessage user
                        && (firstInput || user.message().source() instanceof com.gode.domain.agent.model.valobj.llm.MessageSource.User)) {
                    currentInputSeq = event.seq(); firstInput = false;
                }
            }
            for (int i = 0; i < nodes.size(); i++) {
                // 一轮首条输入也可能是 Fork 子任务的 Context 来源，仍须保护。
                if (nodes.get(i).seq() == currentInputSeq) keepFromIndex = Math.min(keepFromIndex, i);
            }
        }

        if (keepFromIndex <= firstIndex) {
            return Optional.empty();
        }

        ToolPairingBalance balance =
                ToolPairingBalance.from(snapshot);

        // 若边界落在工具组内部，向前扩大保留范围。
        while (keepFromIndex > firstIndex) {
            long seq = nodes.get(keepFromIndex).seq();

            if (balance.balancedBefore(seq)) {
                break;
            }

            keepFromIndex--;
        }

        if (keepFromIndex <= firstIndex) {
            return Optional.empty();
        }

        return Optional.of(
                new CompactionRange(
                        nodes.get(firstIndex).seq(),
                        nodes.get(keepFromIndex - 1).seq()
                )
        );
    }
}
