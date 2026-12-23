package com.gode.domain.agent.service.runtime.session;

import com.gode.domain.agent.model.valobj.context.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SessionTokenUsageTest {
    private static SessionEventData.SubagentUsage delegated(long turn, String task, String child, int start, int end,
                                                           long input, long output, long cached) {
        return new SessionEventData.SubagentUsage(turn, task, child, start, end,
                new TokenUsageTotals(1, 1, input, output, input + output, cached, null, null, 1, false), List.of("child"));
    }

    @Test void includesChildActivationsInTheirParentTurnsWithoutDoubleCountingRepeatedRanges() {
        var log = new SessionLog("parent");
        String task = UUID.randomUUID().toString(), child = UUID.randomUUID().toString();
        log.append(new SessionEventData.TurnStart(1));
        log.append(new SessionEventData.ModelUsage(1, 1, 1, "test", "parent", new TokenUsage(10, 2, null, 10L, null, null)));
        log.append(new SessionEventData.SubagentState(task, "running", "", null));
        var receipt = delegated(1, task, child, 0, 10, 40, 8, 20);
        log.append(receipt);
        log.append(receipt); // Duplicate observation must not double count the same activation.
        log.append(new SessionEventData.SubagentState(task, "completed", "answer", null));
        log.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        assertEquals(70, SessionTokenUsage.read(log).totalTokens());
        assertFalse(SessionTokenUsage.read(log).legacyUntracked());

        log.append(new SessionEventData.TurnStart(2));
        log.append(new SessionEventData.SubagentState(task, "running", "", null));
        assertTrue(SessionTokenUsage.read(log).latestTurn().totals().legacyUntracked());
        log.append(delegated(2, task, child, 10, 20, 5, 1, 2));
        log.append(new SessionEventData.SubagentState(task, "cancelled", "partial", null));
        log.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "parent", new TokenUsage(3, 1)));
        log.append(new SessionEventData.TurnEnd(2, new TurnEndReason.Completed()));
        var usage = SessionTokenUsage.read(log);
        assertEquals(80, usage.totalTokens());
        assertEquals(4, usage.calls());
        assertEquals(10, usage.latestTurn().totals().totalTokens());
        assertEquals(2L, usage.latestTurn().totals().cacheReadTokens());
        assertFalse(usage.legacyUntracked());
        assertEquals(usage, SessionTokenUsage.read(SessionLog.restore("parent", log.events())));
    }

    @Test void missingHistoricalChildUsageIsMarkedPartialAndDoesNotPolluteANewCompleteTurn() {
        var log = new SessionLog("old-child");
        String task = UUID.randomUUID().toString();
        log.append(new SessionEventData.TurnStart(1));
        log.append(new SessionEventData.SubagentState(task, "running", "", null));
        log.append(new SessionEventData.SubagentState(task, "completed", "old answer", null));
        log.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        assertTrue(SessionTokenUsage.read(log).legacyUntracked());
        log.append(new SessionEventData.TurnStart(2));
        log.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "main", new TokenUsage(10, 2)));
        var usage = SessionTokenUsage.read(log);
        assertTrue(usage.legacyUntracked());
        assertFalse(usage.latestTurn().totals().legacyUntracked());
    }

    @Test void nestedChildReceiptsRollUpOnceAndActivationRangeExcludesOldAndForkSeedUsage() {
        var seed = new SessionLog(UUID.randomUUID().toString());
        seed.append(new SessionEventData.ModelUsage(1, 1, 1, "test", "main", new TokenUsage(100, 20)));
        var child = new SessionLog(UUID.randomUUID().toString());
        child.seed(seed.events());
        child.append(new SessionEventData.SubagentForked(UUID.randomUUID().toString(), seed.sessionId(), child.sessionId(), seed.size()));
        child.append(new SessionEventData.TurnStart(2));
        child.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "child", new TokenUsage(5, 2)));
        child.append(new SessionEventData.TurnEnd(2, new TurnEndReason.Completed()));
        int boundary = child.size();
        String nested = UUID.randomUUID().toString();
        child.append(new SessionEventData.TurnStart(3));
        child.append(new SessionEventData.SubagentState(nested, "running", "", null));
        child.append(delegated(3, nested, UUID.randomUUID().toString(), 0, 10, 8, 2, 4));
        child.append(new SessionEventData.SubagentState(nested, "completed", "nested answer", null));
        child.append(new SessionEventData.ModelUsage(3, 1, 1, "test", "child", new TokenUsage(2, 1)));
        child.append(new SessionEventData.TurnEnd(3, new TurnEndReason.Completed()));
        var activation = SessionTokenUsage.readSince(child, boundary);
        assertEquals(13, activation.totalTokens());
        assertEquals(20, SessionTokenUsage.read(child).totalTokens());

        var parent = new SessionLog("root");
        parent.append(new SessionEventData.TurnStart(1));
        parent.append(new SessionEventData.SubagentUsage(1, UUID.randomUUID().toString(), child.sessionId(), boundary, child.size(), activation.totals(), List.of("child")));
        assertEquals(13, SessionTokenUsage.read(parent).totalTokens());
        assertEquals(2, SessionTokenUsage.read(parent).calls());
    }

    @Test void countsAttemptsAndSuccessfulSummariesFromRawLogAfterReplacement() {
        var log = new SessionLog("usage");
        log.append(new SessionEventData.TurnStart(1));
        var user = log.append(new SessionEventData.UserMessage(new Message.User("u", List.of(new TextBlock("large input")), new MessageSource.User())));
        log.append(new SessionEventData.ModelUsage(1, 1, 1, "test", "model-a", new TokenUsage(40, 20, 120L, 60L, 0L, 5L)));
        log.append(new SessionEventData.ModelUsage(1, 1, 2, "test", "model-a", new TokenUsage(10, 4, null, 10L, 5L, null)));
        var result = new SummaryResult(List.of(new TextBlock("summary")), "test", "model-b", 100,
                new TokenUsage(5, 3, 10L, 2L, 0L, null));
        log.append(new SessionEventData.CompactionSummary("summary-id", new CompactionRange(user.seq(), user.seq()), List.of(user.seq()), 10, result));
        log.append(new SessionEventData.UserMessage(new Message.User("s", List.of(new TextBlock("summary")), new MessageSource.Context("context-compaction"))),
                new SurfaceOp.Replace(user.seq(), user.seq()));
        log.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        var usage = SessionTokenUsage.read(log);
        assertEquals(3, usage.calls());
        assertEquals(3, usage.reportedCalls());
        assertEquals(132, usage.inputTokens());
        assertEquals(27, usage.outputTokens());
        assertEquals(159, usage.totalTokens()); // Reasoning is already in output, not +5 again.
        assertEquals(72L, usage.cacheReadTokens());
        assertEquals(5L, usage.cacheWriteTokens());
        assertEquals(5L, usage.reasoningTokens());
        assertEquals(3, usage.cacheReportedCalls());
        assertEquals(1, usage.latestTurn().turn());
        assertEquals("completed", usage.latestTurn().status());
        assertEquals(List.of("model-a", "model-b"), usage.latestTurn().models());
        assertEquals(159, usage.latestTurn().totals().totalTokens());
        assertFalse(usage.legacyUntracked());
        assertEquals(usage, SessionTokenUsage.read(SessionLog.restore("usage", log.events())));
    }

    @Test void unknownAndExplicitZeroStayDifferentAndLegacyIsNotFabricated() {
        var log = new SessionLog("unknown");
        log.append(new SessionEventData.ModelUsage(1, 1, 1, "test", "model", null));
        var missing = SessionTokenUsage.read(log);
        assertEquals(1, missing.calls());
        assertEquals(0, missing.reportedCalls());
        assertNull(missing.cacheReadTokens());
        assertEquals(0, missing.latestTurn().totals().reportedCalls());
        assertNull(missing.latestTurn().totals().cacheReadTokens());
        log.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "model", new TokenUsage(0, 0, 0L, 0L, null, null)));
        log.append(new SessionEventData.ModelUsage(3, 1, 1, "test", "model", new TokenUsage(12, 2)));
        log.append(new SessionEventData.AssistantMessage(4, 1, new Message.Assistant("old", List.of(new TextBlock("legacy")), new MessageSource.Model("test", "model")), false));
        var usage = SessionTokenUsage.read(log);
        assertEquals(3, usage.calls());
        assertEquals(2, usage.reportedCalls());
        assertEquals(1, usage.cacheReportedCalls());
        assertEquals(0L, usage.cacheReadTokens());
        assertNull(usage.cacheWriteTokens());
        assertTrue(usage.legacyUntracked());
        assertEquals(14, usage.totalTokens());
    }

    @Test void forkHistoryIsContextNotANewCharge() {
        var parent = new SessionLog(UUID.randomUUID().toString());
        parent.append(new SessionEventData.ModelUsage(1, 1, 1, "test", "model", new TokenUsage(100, 50)));
        var child = new SessionLog(UUID.randomUUID().toString());
        child.seed(parent.events());
        child.append(new SessionEventData.SubagentForked(UUID.randomUUID().toString(), parent.sessionId(), child.sessionId(), 1));
        child.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "model", new TokenUsage(10, 5)));
        assertEquals(1, SessionTokenUsage.read(child).calls());
        assertEquals(15, SessionTokenUsage.read(child).totalTokens());
        assertEquals(150, SessionTokenUsage.read(parent).totalTokens());
        assertEquals(15, SessionTokenUsage.read(child).latestTurn().totals().totalTokens());
    }

    @Test void groupsAllStepsAndRetryAttemptsThenResetsForNewTurnIncludingCancellation() {
        var log = new SessionLog("rounds");
        log.append(new SessionEventData.TurnStart(1));
        log.append(new SessionEventData.ModelUsage(1, 1, 1, "test", "model", new TokenUsage(10, 1, null, 5L, null, null)));
        log.append(new SessionEventData.ModelUsage(1, 1, 2, "test", "model", new TokenUsage(20, 2, null, 10L, null, null)));
        log.append(new SessionEventData.ModelUsage(1, 2, 1, "test", "model", new TokenUsage(30, 3, null, 20L, null, null)));
        log.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        var first = SessionTokenUsage.read(log).latestTurn();
        assertEquals(3, first.totals().calls());
        assertEquals(95, first.totals().inputTokens());
        assertEquals(6, first.totals().outputTokens());
        assertEquals(101, first.totals().totalTokens());
        assertEquals(35L, first.totals().cacheReadTokens());

        log.append(new SessionEventData.TurnStart(2));
        var starting = SessionTokenUsage.read(log);
        assertEquals(101, starting.totalTokens());
        assertEquals(2, starting.latestTurn().turn());
        assertEquals("running", starting.latestTurn().status());
        assertEquals(0, starting.latestTurn().totals().calls());
        assertNull(starting.latestTurn().totals().cacheReadTokens());

        log.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "model", new TokenUsage(7, 2)));
        log.append(new SessionEventData.ModelUsage(2, 2, 1, "test", "model", null));
        log.append(new SessionEventData.TurnEnd(2, new TurnEndReason.Aborted(TurnEndReason.CancelCause.USER, "stopped")));
        var stopped = SessionTokenUsage.read(log);
        assertEquals(110, stopped.totalTokens());
        assertEquals(5, stopped.calls());
        assertEquals(9, stopped.latestTurn().totals().totalTokens());
        assertEquals(2, stopped.latestTurn().totals().calls());
        assertEquals(1, stopped.latestTurn().totals().reportedCalls());
        assertEquals("aborted", stopped.latestTurn().status());
        assertEquals(101, first.totals().totalTokens());
        assertEquals(stopped, SessionTokenUsage.read(SessionLog.restore("rounds", log.events())));
    }

    @Test void oldUntrackedTurnsDoNotMakeANewFullyReportedTurnPartial() {
        var log = new SessionLog("legacy");
        log.append(new SessionEventData.TurnStart(1));
        log.append(new SessionEventData.AssistantMessage(1, 1, new Message.Assistant("old", List.of(new TextBlock("legacy")), new MessageSource.Model("test", "model")), false));
        log.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        log.append(new SessionEventData.TurnStart(2));
        log.append(new SessionEventData.ModelUsage(2, 1, 1, "test", "model", new TokenUsage(4, 2, null, 6L, null, null)));
        log.append(new SessionEventData.TurnEnd(2, new TurnEndReason.Completed()));
        var usage = SessionTokenUsage.read(log);
        assertTrue(usage.legacyUntracked());
        assertFalse(usage.latestTurn().totals().legacyUntracked());
        assertEquals(10, usage.latestTurn().totals().inputTokens());
        assertEquals(6L, usage.latestTurn().totals().cacheReadTokens());
    }
}
