package com.gode.infrastructure.adapter.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.*;
import com.gode.domain.agent.model.valobj.context.*;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.*;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import io.opentelemetry.api.common.AttributeKey;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.gode.infrastructure.adapter.telemetry.RuntimeTelemetryTest.*;

class CompactionTelemetryTest {
    final ObjectMapper json = new ObjectMapper();
    final HeuristicTokenEstimator estimator = new HeuristicTokenEstimator(json);
    final ContextTokenMeter meter = new ContextTokenMeter(estimator);
    final List<ToolSchema> tools = List.of(new ToolSchema("read", "Fixed tool definition ".repeat(10), json.createObjectNode().put("type", "object")));

    Message.User user(String text) { return new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(text)), new MessageSource.User()); }
    IContextSummarizerPort summarizer() { return (input, token) -> CompletableFuture.completedFuture(
            new SummaryResult(List.of(new TextBlock("Preserved facts. Continue the current task.")), "test", "test", 128, null)); }

    SessionLog history(boolean prune, boolean longHistory) {
        var log = new SessionLog(UUID.randomUUID().toString());
        log.append(new SessionEventData.UserMessage(user(longHistory ? "old background ".repeat(700) : "read the data")));
        if (prune) {
            var call = new ToolCallBlock("read-call", "read", "{}");
            log.append(new SessionEventData.AssistantMessage(1, 1, new Message.Assistant("assistant", List.of(call), new MessageSource.Model("test", "test")), false));
            log.append(new SessionEventData.ToolCall(1, 1, call));
            log.append(new SessionEventData.ToolResult(1, 1, new Message.ToolResult("result",
                    List.of(new TextBlock("data ".repeat(1600))), new MessageSource.Tool("read"), call.id(), false)));
        } else {
            log.append(new SessionEventData.AssistantMessage(1, 1, new Message.Assistant("assistant", List.of(new TextBlock("done")), new MessageSource.Model("test", "test")), false));
        }
        log.append(new SessionEventData.UserMessage(user("continue")));
        return log;
    }

    void assertPair(Fixture f, long before, long after) {
        var span = f.one("context.compaction");
        assertEquals(before, span.getAttributes().get(AttributeKey.longKey("gode.context.tokens_before")));
        assertEquals(after, span.getAttributes().get(AttributeKey.longKey("gode.context.tokens_after")));
        assertEquals(1d - (double) after / before,
                span.getAttributes().get(AttributeKey.doubleKey("gode.context.reduction_ratio")), 0.0000001);
        for (var pair : Map.of("gode.context.tokens_before", before, "gode.context.tokens_after", after).entrySet()) {
            var histogram = f.metrics.collectAllMetrics().stream().filter(m -> m.getName().equals(pair.getKey())).findFirst().orElseThrow();
            assertEquals(1, histogram.getHistogramData().getPoints().stream().mapToLong(p -> p.getCount()).sum());
            assertEquals(pair.getValue().doubleValue(), histogram.getHistogramData().getPoints().stream().mapToDouble(p -> p.getSum()).sum(), .0001);
        }
        f.balanced();
    }

    @Test void summaryMeasuresCommittedContextWithTheSameToolSnapshot() {
        try (var f = new Fixture()) {
            var log = history(false, true);long before = meter.measure(log, tools).totalTokens();
            var operation = f.telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, IRuntimeTelemetry.NONE, Map.of("gode.compaction.mode", "automatic"));
            var result = new CompactionCoordinator(estimator, summarizer()).compactIfNeeded(log, tools,
                    new CompactionBudget(4096, 128, 0, .4, 0), new CancellationSource().token(), f.telemetry, operation).toCompletableFuture().join();
            operation.finish("compacted", null); operation.finish("compacted", null);
            assertInstanceOf(CompactionResult.Compacted.class, result);
            long after = meter.measure(log, tools).totalTokens();assertTrue(after < before);
            assertPair(f, before, after);
        }
    }

    @Test void toolPruningMeasuresBeforePruningWithoutCallingSummaryModel() {
        try (var f = new Fixture()) {
            var log = history(true, false);long before = meter.measure(log, tools).totalTokens();
            var called = new AtomicInteger();
            IContextSummarizerPort summary = (input, token) -> { called.incrementAndGet(); return summarizer().summarize(input, token); };
            var operation = f.telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, IRuntimeTelemetry.NONE, Map.of("gode.compaction.mode", "automatic"));
            var result = new CompactionCoordinator(estimator, summary, new ToolResultPruner(new ToolResultPruneOptions(500, 100, 100)))
                    .compactIfNeeded(log, tools, new CompactionBudget(4096, 128, 0, .4, 0), new CancellationSource().token(), f.telemetry, operation)
                    .toCompletableFuture().join();
            operation.finish("pruned", null);
            assertInstanceOf(CompactionResult.Pruned.class, result);assertEquals(0, called.get());
            assertPair(f, before, meter.measure(log, tools).totalTokens());
        }
    }

    @Test void pruneThenSummarizeKeepsTheOriginalBeforeEstimate() {
        try (var f = new Fixture()) {
            var log = history(true, true);long before = meter.measure(log, tools).totalTokens();
            var operation = f.telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, IRuntimeTelemetry.NONE, Map.of("gode.compaction.mode", "automatic"));
            var result = new CompactionCoordinator(estimator, summarizer(), new ToolResultPruner(new ToolResultPruneOptions(500, 100, 100)))
                    .compactIfNeeded(log, tools, new CompactionBudget(4096, 128, 0, .4, 0), new CancellationSource().token(), f.telemetry, operation)
                    .toCompletableFuture().join();
            operation.finish("compacted", null);
            assertInstanceOf(CompactionResult.Compacted.class, result);
            assertTrue(result.measurement().totalTokens() < before); // result measurement is already post-pruning
            assertPair(f, before, meter.measure(log, tools).totalTokens());
        }
    }

    @Test void skippedAndFailedAttemptsDoNotInventSuccessfulReductionSamples() {
        try (var f = new Fixture()) {
            var log = history(false, false);
            var skipped = f.telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, IRuntimeTelemetry.NONE, Map.of("gode.compaction.mode", "automatic"));
            var result = new CompactionCoordinator(estimator, summarizer()).compactIfNeeded(log, tools,
                    new CompactionBudget(4096, 128, 0, .8, 0), new CancellationSource().token(), f.telemetry, skipped).toCompletableFuture().join();
            assertInstanceOf(CompactionResult.Skipped.class, result);skipped.finish("skipped", null);
            var failing = history(false, true);
            var failed = f.telemetry.start(IRuntimeTelemetry.Kind.COMPACTION, IRuntimeTelemetry.NONE, Map.of("gode.compaction.mode", "automatic"));
            IContextSummarizerPort broken = (input, token) -> CompletableFuture.failedFuture(new IllegalStateException("summary failed"));
            assertThrows(CompletionException.class, () -> new CompactionCoordinator(estimator, broken).compactIfNeeded(failing, tools,
                    new CompactionBudget(4096, 128, 0, .4, 0), new CancellationSource().token(), f.telemetry, failed).toCompletableFuture().join());
            failed.finish("error", "SUMMARY_FAILED");
            var last = f.all("context.compaction").get(1);
            assertNotNull(last.getAttributes().get(AttributeKey.longKey("gode.context.tokens_before")));
            assertNull(last.getAttributes().get(AttributeKey.longKey("gode.context.tokens_after")));
            assertTrue(f.metrics.collectAllMetrics().stream().filter(m -> m.getName().startsWith("gode.context.tokens_"))
                    .allMatch(m -> m.getHistogramData().getPoints().isEmpty()));
            f.balanced();
        }
    }

    @Test void observationFailureCannotInvalidateCommittedSummary() {
        var log = history(false, true);
        IRuntimeTelemetry.Operation broken = new IRuntimeTelemetry.Operation() {
            public void attribute(String key, Object value) { throw new IllegalStateException("monitor failed"); }
            public void firstOutput() {}
            public void usage(TokenUsage usage) {}
            public void finish(String outcome, String errorType) {}
        };
        assertInstanceOf(CompactionResult.Compacted.class, new CompactionCoordinator(estimator, summarizer())
                .compactIfNeeded(log, tools, new CompactionBudget(4096, 128, 0, .4, 0), new CancellationSource().token(), IRuntimeTelemetry.NOOP, broken)
                .toCompletableFuture().join());
    }
}
