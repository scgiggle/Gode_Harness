package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.model.valobj.context.TokenMeasurement;
import com.gode.domain.agent.model.valobj.context.TokenSurfaceNode;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.model.valobj.session.SessionEvent;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.session.SessionSurface;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 基于同一份会话快照，估算当前可见消息和工具定义的用量。
 */
public final class ContextTokenMeter {

    private final HeuristicTokenEstimator estimator;

    public ContextTokenMeter(HeuristicTokenEstimator estimator) {
        this.estimator = Objects.requireNonNull(
                estimator,
                "estimator"
        );
    }

    /**
     * 按当前模型可见顺序计量，不修改会话日志。
     *
     * @param session 要读取的会话日志
     * @param tools   本次提供给模型的工具定义
     * @return 输入用量估算快照，不含输出预留和服务端 usage 校准
     */
    public TokenMeasurement measure(
            SessionLog session,
            List<ToolSchema> tools
    ) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(tools, "tools");

        // 只读取一次日志，后续操作都使用这份快照。
        List<SessionEvent> snapshot = session.events();

        List<ToolSchema> toolSnapshot = List.copyOf(tools);

        List<Long> visibleSeqs = SessionSurface.derive(snapshot);

        List<TokenSurfaceNode> nodes = new ArrayList<>();

        for (long seq : visibleSeqs) {
            SessionEvent event =
                    snapshot.get(Math.toIntExact(seq));

            Message message =
                    SessionLog.deriveMessage(event.data());

            long tokens = message == null
                    ? 0
                    : estimator.estimateMessage(message);

            nodes.add(new TokenSurfaceNode(seq, tokens));
        }

        long toolsTokens = estimator.estimateTools(toolSnapshot);

        return new TokenMeasurement(
                snapshot.size(),
                toolsTokens,
                nodes
        );
    }
}
