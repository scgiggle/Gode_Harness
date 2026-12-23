package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.context.*;
import com.gode.domain.agent.model.valobj.llm.ToolSchema;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import java.util.List;
import java.util.concurrent.CompletionStage;

/** Loop 使用的压缩能力；策略自行计量并提交日志事件，失败不得删除原始历史。 */
public interface IContextCompaction {
    CompletionStage<CompactionResult> compactIfNeeded(SessionLog session, List<ToolSchema> tools,
            CompactionBudget budget, CancellationToken cancellation);
    CompletionStage<OverflowRecoveryResult> recoverOverflow(SessionLog session, List<ToolSchema> tools,
            CancellationToken cancellation);

    /** 观察上下文显式传入；原有第三方策略不必依赖任何监控 SDK。 */
    default CompletionStage<CompactionResult> compactIfNeeded(SessionLog session, List<ToolSchema> tools,
            CompactionBudget budget, CancellationToken cancellation, IRuntimeTelemetry telemetry,
            IRuntimeTelemetry.Operation parent) {
        return compactIfNeeded(session, tools, budget, cancellation);
    }
    default CompletionStage<OverflowRecoveryResult> recoverOverflow(SessionLog session, List<ToolSchema> tools,
            CancellationToken cancellation, IRuntimeTelemetry telemetry, IRuntimeTelemetry.Operation parent) {
        return recoverOverflow(session, tools, cancellation);
    }
}
