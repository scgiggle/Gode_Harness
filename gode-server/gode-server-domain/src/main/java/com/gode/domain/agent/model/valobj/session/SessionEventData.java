package com.gode.domain.agent.model.valobj.session;

import com.gode.domain.agent.model.valobj.context.CompactionRange;
import com.gode.domain.agent.model.valobj.context.SummaryResult;
import com.gode.domain.agent.model.valobj.context.OverflowRecoveryResult;
import com.gode.domain.agent.model.valobj.llm.LlmFailure;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;

import java.util.List;
import java.util.Objects;
import com.gode.domain.agent.model.valobj.task.TodoItem;
import com.gode.domain.agent.model.valobj.approval.*;

/**
 * 会话事件的数据。
 */
public sealed interface SessionEventData
        permits SessionEventData.TurnStart,
                SessionEventData.TurnEnd,
                SessionEventData.StepStart,
                SessionEventData.StepEnd,
                SessionEventData.ModelRequestError,
                SessionEventData.ModelUsage,
                SessionEventData.ContextOverflowRecovery,
                SessionEventData.SystemMessage,
                SessionEventData.DeveloperMessage,
                SessionEventData.UserMessage,
                SessionEventData.AssistantMessage,
                SessionEventData.ToolCall,
                SessionEventData.ToolResult,
                SessionEventData.CompactionPrune,
                SessionEventData.CompactionStart,
                SessionEventData.CompactionSummary,
                SessionEventData.CompactionEnd,
                SessionEventData.TodoWrite,
                SessionEventData.ApprovalRequested,
                SessionEventData.ApprovalResolved,
                SessionEventData.InboxQueued,
                SessionEventData.InboxSettled,
                SessionEventData.QuestionRequested,
                SessionEventData.QuestionResolved,
                SessionEventData.SubagentLinked,
                SessionEventData.SubagentForked,
                SessionEventData.SubagentStructuredResult,
                SessionEventData.SubagentOutputRequested,
                SessionEventData.SubagentState,
                SessionEventData.SubagentUsage,
                SessionEventData.SubagentNotified,
                SessionEventData.ProblemContextSaved,
                SessionEventData.ProblemContextSelected,
                SessionEventData.InboxContextQueued {

    String type();

    /** 内容寻址的不可变快照，不直接进入模型历史。 */
    record ProblemContextSaved(String hash, String text) implements SessionEventData {
        public ProblemContextSaved {
            if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid snapshot hash");
            Objects.requireNonNull(text);
            if (!hash.equals(com.gode.domain.agent.model.valobj.context.ProblemContextInput.hash(text)))
                throw new IllegalArgumentException("Snapshot hash does not match content");
        }
        public String type() { return "context/problem-saved"; }
    }

    /** 只在对应用户消息提交/领取时生效，null 引用明确表示未选择题目或未附带代码。 */
    record ProblemContextSelected(String messageId, String problemHash, String codeHash,
                                  String action, String reason) implements SessionEventData {
        public ProblemContextSelected {
            Objects.requireNonNull(messageId); Objects.requireNonNull(action); Objects.requireNonNull(reason);
            if (messageId.isBlank() || (problemHash == null && codeHash != null)) throw new IllegalArgumentException("Invalid context selection");
            for (String value : new String[] {problemHash, codeHash})
                if (value != null && !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid context reference");
        }
        public String type() { return "context/problem-selected"; }
    }

    /** 排队的资料随消息一起持久化；取消未领取消息不会改变当前上下文选择。 */
    record InboxContextQueued(com.gode.domain.agent.model.valobj.runtime.AgentInput input) implements SessionEventData {
        public InboxContextQueued { Objects.requireNonNull(input); }
        public String type() { return "inbox/context-queued"; }
    }

    /** 子任务本次执行区间的用量快照，连同终态原子提交；续发不会重复计算旧区间。 */
    record SubagentUsage(long turn, String taskId, String childSessionId, int startSeq, int endSeq,
                         com.gode.domain.agent.model.valobj.llm.TokenUsageTotals totals,
                         List<String> models) implements SessionEventData {
        public SubagentUsage {
            if (turn < 1 || startSeq < 0 || endSeq < startSeq) throw new IllegalArgumentException("Invalid child usage range");
            java.util.UUID.fromString(taskId);
            java.util.UUID.fromString(childSessionId);
            Objects.requireNonNull(totals, "totals");
            models = List.copyOf(models);
        }
        public String type() { return "subagent/usage"; }
    }

    /** 每次实际请求只提交最终用量快照；null 表示服务方没有报告，不能视为零。 */
    record ModelUsage(long turn, long step, int attempt, String provider, String model,
                      com.gode.domain.agent.model.valobj.llm.TokenUsage usage) implements SessionEventData {
        public ModelUsage {
            if (turn < 1 || step < 1 || attempt < 1) throw new IllegalArgumentException("Invalid model call coordinates");
            Objects.requireNonNull(provider, "provider");
            Objects.requireNonNull(model, "model");
        }
        public String type() { return "model/usage"; }
    }

    /** 每次执行的结果协议仅作审计，不是冷恢复后自动沿用的 Agent 配置。null 表示文本。 */
    record SubagentOutputRequested(String taskId, com.fasterxml.jackson.databind.JsonNode schema) implements SessionEventData {
        public SubagentOutputRequested {
            java.util.UUID.fromString(taskId);
            if (schema != null && !schema.isObject()) throw new IllegalArgumentException("Output schema must be an object");
            schema = schema == null ? null : schema.deepCopy();
        }
        @Override public com.fasterxml.jackson.databind.JsonNode schema() { return schema == null ? null : schema.deepCopy(); }
        public String type() { return "subagent/output-requested"; }
    }

    /** 仅记录已成功提交的结构化值；新事件不改变既有子任务状态事件的格式。 */
    record SubagentStructuredResult(String taskId, com.fasterxml.jackson.databind.JsonNode value) implements SessionEventData {
        public SubagentStructuredResult {
            java.util.UUID.fromString(taskId);
            Objects.requireNonNull(value);
            if (!value.isObject()) throw new IllegalArgumentException("Structured result must be an object");
            value = value.deepCopy();
        }
        @Override public com.fasterxml.jackson.databind.JsonNode value() { return value.deepCopy(); }
        public String type() { return "subagent/structured-result"; }
    }

    /** 新事件保持旧 Spawn 日志格式不变；种子边界在创建时固定，继续时不重新复制。 */
    record SubagentForked(String taskId, String parentSessionId, String childSessionId,
                         int seedLength) implements SessionEventData {
        public SubagentForked {
            java.util.UUID.fromString(taskId);
            java.util.UUID.fromString(parentSessionId);
            java.util.UUID.fromString(childSessionId);
            if (seedLength < 0) throw new IllegalArgumentException("Invalid fork seed length");
        }
        public String type() { return "subagent/forked"; }
    }

    /** Both sessions retain their relationship; these are audit events, not model messages. */
    record SubagentLinked(String taskId, String parentSessionId, String childSessionId, String profile, int depth, List<String> tools) implements SessionEventData {
        public SubagentLinked {
            java.util.UUID.fromString(taskId); java.util.UUID.fromString(parentSessionId); java.util.UUID.fromString(childSessionId);
            Objects.requireNonNull(profile); tools = List.copyOf(tools);
            if (depth < 1) throw new IllegalArgumentException("Invalid child depth");
        }
        public String type() { return "subagent/linked"; }
    }
    record SubagentNotified(String taskId) implements SessionEventData {
        public SubagentNotified { java.util.UUID.fromString(taskId); }
        public String type() { return "subagent/notified"; }
    }
    record SubagentState(String taskId, String status, String result, String errorCode) implements SessionEventData {
        public SubagentState { java.util.UUID.fromString(taskId); Objects.requireNonNull(status); Objects.requireNonNull(result); }
        public String type() { return "subagent/state"; }
    }


    /** 排队中的消息暂不进入模型上下文，claim 后才提交 UserMessage。 */
    record InboxQueued(Message.User message) implements SessionEventData {
        public InboxQueued { Objects.requireNonNull(message); }
        public String type() { return "inbox/queued"; }
    }
    record InboxSettled(String messageId, boolean claimed) implements SessionEventData {
        public InboxSettled { Objects.requireNonNull(messageId); }
        public String type() { return "inbox/settled"; }
    }
    record QuestionRequested(com.gode.domain.agent.model.valobj.interaction.UserQuestionRequest request) implements SessionEventData {
        public QuestionRequested { Objects.requireNonNull(request); }
        public String type() { return "question/requested"; }
    }
    record QuestionResolved(String questionId, com.gode.domain.agent.model.valobj.interaction.UserQuestionAnswer answer) implements SessionEventData {
        public QuestionResolved { java.util.UUID.fromString(Objects.requireNonNull(questionId)); Objects.requireNonNull(answer); }
        public String type() { return "question/resolved"; }
    }

    record TodoWrite(List<TodoItem> todos) implements SessionEventData {
        public TodoWrite { todos = TodoItem.snapshot(todos); }
        public String type() { return "todo/write"; }
    }
    record ApprovalRequested(ApprovalRequest request) implements SessionEventData {
        public ApprovalRequested { Objects.requireNonNull(request); }
        public String type() { return "approval/requested"; }
    }
    record ApprovalResolved(String approvalId, ApprovalOutcome outcome) implements SessionEventData {
        public ApprovalResolved {
            java.util.UUID.fromString(Objects.requireNonNull(approvalId)); Objects.requireNonNull(outcome);
        }
        public String type() { return "approval/resolved"; }
    }

    /** 请求失败记录不进入模型可见消息；attempt 从 1 开始，最多为 2。 */
    record ModelRequestError(
            long turn, long step, int attempt, LlmFailure failure
    ) implements SessionEventData {
        public ModelRequestError {
            requirePosition(turn, step);
            if (attempt < 1 || attempt > 2) {
                throw new IllegalArgumentException("Invalid model request attempt");
            }
            Objects.requireNonNull(failure, "failure");
        }

        @Override
        public String type() {
            return "model/request-error";
        }
    }

    /** 恢复的前后估算、替换证据及重试决定，不进入模型可见消息。 */
    record ContextOverflowRecovery(
            long turn, long step, OverflowRecoveryResult result
    ) implements SessionEventData {
        public ContextOverflowRecovery {
            requirePosition(turn, step);
            Objects.requireNonNull(result, "result");
        }

        @Override
        public String type() {
            return "context/overflow-recovery";
        }
    }

    /** 一轮任务开始。 */
    record TurnStart(long turn) implements SessionEventData {

        public TurnStart {
            requireNonNegative(turn, "turn");
        }

        @Override
        public String type() {
            return "turn/start";
        }
    }

    /** 一轮任务结束。 */
    record TurnEnd(
            long turn,
            TurnEndReason reason
    ) implements SessionEventData {

        public TurnEnd {
            requireNonNegative(turn, "turn");
            Objects.requireNonNull(reason, "reason");
        }

        @Override
        public String type() {
            return "turn/end";
        }
    }

    /**
     * 一个步骤开始。
     * 一个步骤包括模型请求（明确超限时可恢复重发一次），以及它提出的工具调用。
     */
    record StepStart(
            long turn,
            long step
    ) implements SessionEventData {

        public StepStart {
            requirePosition(turn, step);
        }

        @Override
        public String type() {
            return "step/start";
        }
    }

    /** 一个步骤结束。 */
    record StepEnd(
            long turn,
            long step
    ) implements SessionEventData {

        public StepEnd {
            requirePosition(turn, step);
        }

        @Override
        public String type() {
            return "step/end";
        }
    }

    /** 系统提示词进入模型历史。 */
    record SystemMessage(
            long turn,
            long step,
            Message.System message
    ) implements SessionEventData {

        public SystemMessage {
            requirePosition(turn, step);
            Objects.requireNonNull(message, "message");
        }

        @Override
        public String type() {
            return "system/message";
        }
    }

    /** 开发者消息进入模型历史。 */
    record DeveloperMessage(
            long turn,
            long step,
            Message.Developer message
    ) implements SessionEventData {

        public DeveloperMessage {
            requirePosition(turn, step);
            Objects.requireNonNull(message, "message");
        }

        @Override
        public String type() {
            return "developer/message";
        }
    }

    /** 用户输入或上下文消息进入模型历史。 */
    record UserMessage(Message.User message) implements SessionEventData {

        public UserMessage {
            Objects.requireNonNull(message, "message");
        }

        @Override
        public String type() {
            return "user/message";
        }
    }

    /**
     * 已提交的助手消息。
     *
     * @param interrupted 是否是在取消时保留下来的部分输出
     */
    record AssistantMessage(
            long turn,
            long step,
            Message.Assistant message,
            boolean interrupted
    ) implements SessionEventData {

        public AssistantMessage {
            requirePosition(turn, step);
            Objects.requireNonNull(message, "message");
        }

        @Override
        public String type() {
            return "assistant/message";
        }
    }

    /**
     * 记录模型提出的一次工具调用。
     * 该事件本身不证明工具已经开始或完成执行。
     */
    record ToolCall(
            long turn,
            long step,
            ToolCallBlock call
    ) implements SessionEventData {

        public ToolCall {
            requirePosition(turn, step);
            Objects.requireNonNull(call, "call");
        }

        @Override
        public String type() {
            return "tool/call";
        }
    }

    /** 工具结果进入模型历史。 */
    record ToolResult(
            long turn,
            long step,
            Message.ToolResult message
    ) implements SessionEventData {

        public ToolResult {
            requirePosition(turn, step);
            Objects.requireNonNull(message, "message");
        }

        @Override
        public String type() {
            return "tool/result";
        }
    }

    /**
     * 单条工具结果裁剪的来源及旧估算用量，不进入模型可见历史。
     * 实际替换由紧随其后的 tool/result(Replace) 完成。
     */
    record CompactionPrune(
            CompactionRange range,
            List<Long> shadowedSeqs,
            long shadowedTokens
    ) implements SessionEventData {

        public CompactionPrune {
            shadowedSeqs = snapshotShadowedSeqs(range, shadowedSeqs);
            if (range.startSeq() != range.endSeq() || shadowedSeqs.size() != 1) {
                throw new IllegalArgumentException(
                        "Tool-result pruning must shadow exactly one event"
                );
            }
            requireNonNegative(shadowedTokens, "shadowedTokens");
        }

        @Override
        public String type() {
            return "compaction/prune";
        }
    }

    /** 开始一次实际的摘要生成尝试，不进入模型可见历史。 */
    record CompactionStart(
            String compactionId,
            CompactionRange range,
            List<Long> shadowedSeqs,
            long shadowedTokens
    ) implements SessionEventData {

        public CompactionStart {
            requireText(compactionId, "compactionId");
            shadowedSeqs = snapshotShadowedSeqs(range, shadowedSeqs);
            requireNonNegative(shadowedTokens, "shadowedTokens");
        }

        @Override
        public String type() {
            return "compaction/start";
        }
    }

    /** 与检查点一起提交的摘要记录，保留模型、用量和被替换区域信息。 */
    record CompactionSummary(
            String compactionId,
            CompactionRange range,
            List<Long> shadowedSeqs,
            long shadowedTokens,
            SummaryResult result
    ) implements SessionEventData {

        public CompactionSummary {
            requireText(compactionId, "compactionId");
            shadowedSeqs = snapshotShadowedSeqs(range, shadowedSeqs);
            requireNonNegative(shadowedTokens, "shadowedTokens");
            Objects.requireNonNull(result, "result");
        }

        @Override
        public String type() {
            return "compaction/summary";
        }
    }

    /** 一次已开始的压缩尝试结束，成功时没有错误信息。 */
    record CompactionEnd(
            String compactionId,
            Status status,
            String errorCode,
            String errorMessage
    ) implements SessionEventData {

        public enum Status {
            SUCCESS,
            FAILED,
            CANCELLED
        }

        public CompactionEnd {
            requireText(compactionId, "compactionId");
            Objects.requireNonNull(status, "status");

            if (status == Status.SUCCESS) {
                if (errorCode != null || errorMessage != null) {
                    throw new IllegalArgumentException(
                            "Successful compaction must not carry an error"
                    );
                }
            } else {
                requireText(errorCode, "errorCode");
                requireText(errorMessage, "errorMessage");
            }
        }

        @Override
        public String type() {
            return "compaction/end";
        }
    }

    private static List<Long> snapshotShadowedSeqs(
            CompactionRange range,
            List<Long> seqs
    ) {
        Objects.requireNonNull(range, "range");
        List<Long> snapshot = List.copyOf(seqs);

        if (snapshot.isEmpty()
                || snapshot.get(0) != range.startSeq()
                || snapshot.get(snapshot.size() - 1) != range.endSeq()) {
            throw new IllegalArgumentException(
                    "Shadowed sequences must match the range endpoints"
            );
        }

        for (long seq : snapshot) {
            requireNonNegative(seq, "shadowedSeq");
        }

        return snapshot;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requirePosition(long turn, long step) {
        requireNonNegative(turn, "turn");
        requireNonNegative(step, "step");
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }
}
