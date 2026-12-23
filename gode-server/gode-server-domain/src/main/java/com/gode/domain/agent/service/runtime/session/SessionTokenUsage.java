package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.llm.TokenUsage;
import com.gode.domain.agent.model.valobj.llm.TokenUsageTotals;
import com.gode.domain.agent.model.valobj.session.SessionEventData;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 从原始日志统计，压缩/裁剪不减少已发生的消耗；Fork 的继承前缀不重复收费。 */
public record SessionTokenUsage(
        int calls, int reportedCalls, long inputTokens, long outputTokens, long totalTokens,
        Long cacheReadTokens, Long cacheWriteTokens, Long reasoningTokens,
        int cacheReportedCalls, boolean legacyUntracked, TurnUsage latestTurn
) {
    public record TurnUsage(long turn, String status, List<String> models, TokenUsageTotals totals) {
        public TurnUsage { models = List.copyOf(models); }
    }

    public static SessionTokenUsage read(SessionLog session) {
        return readSince(session, 0);
    }

    /** 子 Agent 每次激活从新轮次开始之前的边界读取，不包含旧执行和 Fork 种子。 */
    public static SessionTokenUsage readSince(SessionLog session, int startSeq) {
        Accumulator totals = new Accumulator();
        var turns = new LinkedHashMap<Long, TurnAccumulator>();
        var delegated = new LinkedHashMap<String, Delegation>();
        Set<String> countedRanges = new HashSet<>();
        TurnAccumulator latest = null;
        TurnAccumulator active = null;
        var events = session.events();
        if (startSeq < 0 || startSeq > events.size()) throw new IllegalArgumentException("Invalid usage start sequence");
        int seedLength = Math.max(startSeq, session.seedLength());
        for (int i = seedLength; i < events.size(); i++) {
            var data = events.get(i).data();
            if (data instanceof SessionEventData.TurnStart start) {
                latest = active = turns.computeIfAbsent(start.turn(), TurnAccumulator::new);
                active.status = "running";
            } else if (data instanceof SessionEventData.ModelUsage usage) {
                latest = turns.computeIfAbsent(usage.turn(), TurnAccumulator::new);
                totals.add(usage.usage(), usage.model());
                latest.totals.add(usage.usage(), usage.model());
                String position = usage.turn() + ":" + usage.step();
                totals.measuredSteps.add(position);
                latest.totals.measuredSteps.add(position);
            } else if (data instanceof SessionEventData.CompactionSummary summary) {
                var result = summary.result();
                totals.add(result.usage(), result.model());
                // 摘要没有独立 turn 字段，按 TurnStart/TurnEnd 边界归入执行它的轮次。
                if (active != null) active.totals.add(result.usage(), result.model());
            } else if (data instanceof SessionEventData.SubagentUsage child) {
                var owner = turns.computeIfAbsent(child.turn(), TurnAccumulator::new);
                var activation = delegated.computeIfAbsent(child.taskId(), ignored -> new Delegation(owner));
                activation.accounted = true;
                String key = child.childSessionId() + ":" + child.startSeq() + ":" + child.endSeq();
                if (countedRanges.add(key)) {
                    totals.merge(child.totals(), child.models());
                    owner.totals.merge(child.totals(), child.models());
                }
            } else if (data instanceof SessionEventData.SubagentState state) {
                if (state.status().equals("running")) {
                    Delegation previous = delegated.put(state.taskId(), new Delegation(active));
                    markMissing(previous, totals);
                } else {
                    Delegation activation = delegated.remove(state.taskId());
                    markMissing(activation == null ? new Delegation(active) : activation, totals);
                }
            } else if (data instanceof SessionEventData.AssistantMessage assistant) {
                latest = turns.computeIfAbsent(assistant.turn(), TurnAccumulator::new);
                String position = assistant.turn() + ":" + assistant.step();
                totals.assistantSteps.add(position);
                latest.totals.assistantSteps.add(position);
            } else if (data instanceof SessionEventData.ModelRequestError error) {
                latest = turns.computeIfAbsent(error.turn(), TurnAccumulator::new);
                String position = error.turn() + ":" + error.step();
                totals.assistantSteps.add(position);
                latest.totals.assistantSteps.add(position);
            } else if (data instanceof SessionEventData.TurnEnd end) {
                latest = turns.computeIfAbsent(end.turn(), TurnAccumulator::new);
                latest.status = end.reason().kind();
                if (active != null && active.turn == end.turn()) active = null;
            }
        }
        delegated.values().forEach(activation -> markMissing(activation, totals));
        TokenUsageTotals all = totals.snapshot();
        return new SessionTokenUsage(totals.calls, totals.reported, totals.input, totals.output,
                all.totalTokens(), totals.read, totals.write, totals.reasoning,
                totals.cacheReported, all.legacyUntracked(), latest == null ? null : latest.snapshot());
    }

    public TokenUsageTotals totals() {
        return new TokenUsageTotals(calls, reportedCalls, inputTokens, outputTokens, totalTokens,
                cacheReadTokens, cacheWriteTokens, reasoningTokens, cacheReportedCalls, legacyUntracked);
    }

    private static final class Delegation {
        final TurnAccumulator owner;
        boolean accounted;
        Delegation(TurnAccumulator owner) { this.owner = owner; }
    }
    private static void markMissing(Delegation activation, Accumulator totals) {
        if (activation == null || activation.accounted) return;
        totals.delegationMissing = true;
        if (activation.owner != null) activation.owner.totals.delegationMissing = true;
    }

    private static final class TurnAccumulator {
        final long turn;
        final Accumulator totals = new Accumulator();
        String status = "unknown";
        TurnAccumulator(long turn) { this.turn = turn; }
        TurnUsage snapshot() { return new TurnUsage(turn, status, List.copyOf(totals.models), totals.snapshot()); }
    }

    private static final class Accumulator {
        int calls, reported, cacheReported;
        long input, output;
        Long read, write, reasoning;
        boolean delegationMissing;
        final Set<String> models = new LinkedHashSet<>();
        final Set<String> measuredSteps = new HashSet<>();
        final Set<String> assistantSteps = new HashSet<>();
        TokenUsageTotals snapshot() {
            boolean legacy = delegationMissing || assistantSteps.stream().anyMatch(position -> !measuredSteps.contains(position));
            return new TokenUsageTotals(calls, reported, input, output, Math.addExact(input, output),
                    read, write, reasoning, cacheReported, legacy);
        }
        void merge(TokenUsageTotals child, List<String> childModels) {
            calls = Math.addExact(calls, child.calls());
            reported = Math.addExact(reported, child.reportedCalls());
            cacheReported = Math.addExact(cacheReported, child.cacheReportedCalls());
            input = Math.addExact(input, child.inputTokens());
            output = Math.addExact(output, child.outputTokens());
            read = addNullable(read, child.cacheReadTokens());
            write = addNullable(write, child.cacheWriteTokens());
            reasoning = addNullable(reasoning, child.reasoningTokens());
            delegationMissing |= child.legacyUntracked();
            models.addAll(childModels);
        }
        void add(TokenUsage usage, String model) {
            calls++;
            models.add(model);
            if (usage == null) return;
            reported++;
            // 内部 inputTokens 不含缓存；页面展示的输入必须把缓存读写加回去。
            input = Math.addExact(input, Math.addExact(usage.inputTokens(),
                    Math.addExact(zero(usage.cacheReadTokens()), zero(usage.cacheWriteTokens()))));
            output = Math.addExact(output, usage.outputTokens());
            if (usage.cacheReadTokens() != null) cacheReported++;
            read = addNullable(read, usage.cacheReadTokens());
            write = addNullable(write, usage.cacheWriteTokens());
            // 推理属于输出的子集，只单列，不能再加到总量。
            reasoning = addNullable(reasoning, usage.reasoningTokens());
        }
        static long zero(Long value) { return value == null ? 0 : value; }
        static Long addNullable(Long left, Long right) {
            if (right == null) return left;
            return Math.addExact(zero(left), right);
        }
    }
}
