package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.MessageSource;
import com.gode.domain.agent.model.valobj.llm.TextBlock;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import com.gode.domain.agent.model.valobj.session.TurnEndReason;
import com.gode.domain.agent.model.valobj.session.SurfaceOp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 重开会话时补记中断，只追加事实，不重新调用模型或工具。 */
public final class InterruptedSessionRecovery {

    private InterruptedSessionRecovery() {
    }

    public static void recover(SessionLog session) {
        synchronized (session) {
            Map<Long, Boolean> turns = new LinkedHashMap<>();
            Map<Position, Boolean> steps = new LinkedHashMap<>();
            Map<String, Boolean> compactions = new LinkedHashMap<>();
            Map<String, Boolean> approvals = new LinkedHashMap<>();
            var snapshot = session.events();
            Map<String, Boolean> questions = new LinkedHashMap<>();
            for (var event : snapshot) {
                var data = event.data();
                if (data instanceof SessionEventData.TurnStart start) {
                    turns.put(start.turn(), true);
                } else if (data instanceof SessionEventData.TurnEnd end) {
                    turns.remove(end.turn());
                } else if (data instanceof SessionEventData.StepStart start) {
                    steps.put(new Position(start.turn(), start.step()), true);
                } else if (data instanceof SessionEventData.StepEnd end) {
                    steps.remove(new Position(end.turn(), end.step()));
                } else if (data instanceof SessionEventData.CompactionStart start) {
                    compactions.put(start.compactionId(), true);
                } else if (data instanceof SessionEventData.CompactionEnd end) {
                    compactions.remove(end.compactionId());
                } else if (data instanceof SessionEventData.ApprovalRequested request) {
                    approvals.put(request.request().id(), true);
                } else if (data instanceof SessionEventData.ApprovalResolved resolved) {
                    approvals.remove(resolved.approvalId());
                } else if (data instanceof SessionEventData.QuestionRequested requested) {
                    questions.put(requested.request().id(), true);
                } else if (data instanceof SessionEventData.QuestionResolved resolved) {
                    questions.remove(resolved.questionId());
                }
            }

            // 按可见顺序配对调用 ID；不把隐藏的旧调用再次补成工具结果。
            Map<String, PendingTool> pending = new LinkedHashMap<>();
            for (long seq : SessionSurface.derive(snapshot)) {
                var data = snapshot.get(Math.toIntExact(seq)).data();
                if (data instanceof SessionEventData.AssistantMessage assistant) {
                    for (var block : assistant.message().content()) {
                        if (block instanceof ToolCallBlock call) {
                            if (pending.putIfAbsent(call.id(), new PendingTool(
                                    assistant.turn(), assistant.step(), call)) != null) {
                                throw new IllegalStateException("Duplicate pending tool call in stored session");
                            }
                        }
                    }
                } else if (data instanceof SessionEventData.ToolResult result) {
                    if (pending.remove(result.message().toolCallId()) == null) {
                        throw new IllegalStateException("Stored tool result has no matching call");
                    }
                }
            }

            List<SessionLog.AppendRequest> repairs = new ArrayList<>();
            // 崩溃前未领取的补充输入仍可查看，但不在重启后擅自执行。
            new SessionInbox(session).clear();
            for (String id : questions.keySet()) repairs.add(new SessionLog.AppendRequest(
                    new SessionEventData.QuestionResolved(id, com.gode.domain.agent.model.valobj.interaction.UserQuestionAnswer.cancelled()), null));
            for (String id : approvals.keySet()) repairs.add(new SessionLog.AppendRequest(
                    new SessionEventData.ApprovalResolved(id, com.gode.domain.agent.model.valobj.approval.ApprovalOutcome.CANCELLED), null));
            for (PendingTool tool : pending.values()) {
                repairs.add(new SessionLog.AppendRequest(new SessionEventData.ToolResult(
                        tool.turn(), tool.step(), new Message.ToolResult(
                                UUID.randomUUID().toString(),
                                List.of(new TextBlock("TOOL_OUTCOME_UNKNOWN: The process was interrupted. "
                                        + "This tool may have produced side effects; do not automatically retry.")),
                                new MessageSource.Tool(tool.call().name()),
                                tool.call().id(), true
                        )), new SurfaceOp.Append()));
            }
            for (String id : compactions.keySet()) {
                repairs.add(new SessionLog.AppendRequest(new SessionEventData.CompactionEnd(
                        id, SessionEventData.CompactionEnd.Status.CANCELLED,
                        "PROCESS_INTERRUPTED", "The previous process ended before compaction completed"
                ), null));
            }
            for (Position step : steps.keySet()) {
                repairs.add(new SessionLog.AppendRequest(
                        new SessionEventData.StepEnd(step.turn(), step.step()), null));
            }
            for (long turn : turns.keySet()) {
                repairs.add(new SessionLog.AppendRequest(new SessionEventData.TurnEnd(
                        turn, new TurnEndReason.Interrupted()
                ), null));
            }
            session.appendBatch(repairs);
        }
    }

    private record Position(long turn, long step) {
    }

    private record PendingTool(long turn, long step, ToolCallBlock call) {
    }
}
