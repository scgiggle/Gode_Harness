package com.gode.infrastructure.adapter.session.plugin;

import com.gode.domain.agent.service.runtime.agent.AgentRegistry;
import com.gode.domain.agent.service.runtime.context.ModelContextRegistry;
import com.gode.domain.agent.service.runtime.plugin.PluginManager;
import com.gode.domain.agent.service.runtime.plugin.service.*;
import com.gode.domain.agent.service.runtime.session.SessionLog;
import com.gode.domain.agent.service.runtime.tool.*;
import com.gode.domain.agent.service.runtime.tool.intercept.ToolInterceptorRegistry;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.SessionEventData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JsonlSessionStoragePluginTest {
    @TempDir Path root;
    @Test void childUsageSnapshotsSurviveJsonlRestoreAndKeepTheirParentTurn() throws Exception {
        String id = UUID.randomUUID().toString(), task = UUID.randomUUID().toString(), child = UUID.randomUUID().toString();
        var receipt = new SessionEventData.SubagentUsage(1, task, child, 3, 14,
                new TokenUsageTotals(2, 1, 10, 4, 14, 6L, null, null, 1, false), List.of("child-model"));
        try (var store = new com.gode.infrastructure.adapter.session.JsonlSessionLogStore(root)) {
            var log = SessionLog.open(id, store);
            log.append(new SessionEventData.TurnStart(1));
            log.append(new SessionEventData.SubagentState(task, "running", "", null));
            log.appendBatch(List.of(new SessionLog.AppendRequest(receipt, null),
                    new SessionLog.AppendRequest(new SessionEventData.SubagentState(task, "cancelled", "partial", null), null)));
            log.append(new SessionEventData.TurnEnd(1, new com.gode.domain.agent.model.valobj.session.TurnEndReason.Completed()));
        }
        try (var store = new com.gode.infrastructure.adapter.session.JsonlSessionLogStore(root)) {
            var restored = SessionLog.open(id, store);
            assertEquals(receipt, restored.events().get(2).data());
            var usage = com.gode.domain.agent.service.runtime.session.SessionTokenUsage.read(restored);
            assertEquals(14, usage.totalTokens());
            assertEquals(2, usage.calls());
            assertEquals(1, usage.reportedCalls());
            assertEquals(14, usage.latestTurn().totals().totalTokens());
            assertEquals(6L, usage.latestTurn().totals().cacheReadTokens());
            assertEquals(List.of("child-model"), usage.latestTurn().models());
        }
    }
    @Test void forkSeedAndMetadataRoundTripWithoutChangingLegacySpawnEvents() throws Exception {
        String parentId = UUID.randomUUID().toString(), childId = UUID.randomUUID().toString(), taskId = UUID.randomUUID().toString();
        java.util.List<com.gode.domain.agent.model.valobj.session.SessionEvent> seed;
        try (var parents = new com.gode.infrastructure.adapter.session.JsonlSessionLogStore(root);
             var children = new com.gode.infrastructure.adapter.session.JsonlSessionLogStore(root.resolve("subagents"))) {
            var parent = SessionLog.open(parentId, parents);
            parent.append(new SessionEventData.TurnStart(1));
            parent.append(new SessionEventData.UserMessage(new Message.User("parent-user", List.of(new TextBlock("original")), new MessageSource.User())));
            parent.append(new SessionEventData.TurnEnd(1, new com.gode.domain.agent.model.valobj.session.TurnEndReason.Completed()));
            seed = parent.events();
            var child = SessionLog.open(childId, children); child.seed(seed);
            child.append(new SessionEventData.SubagentLinked(taskId, parentId, childId, "correctness", 1, List.of()));
            child.append(new SessionEventData.SubagentForked(taskId, parentId, childId, seed.size()));
            child.append(new SessionEventData.UserMessage(new Message.User("child-user", List.of(new TextBlock("child-task")), new MessageSource.Context("subagent-task"))));
            assertEquals(1, parents.history(0, 50).sessions().size());
        }
        try (var children = new com.gode.infrastructure.adapter.session.JsonlSessionLogStore(root.resolve("subagents"))) {
            var child = SessionLog.open(childId, children);
            assertEquals(seed, child.events().subList(0, seed.size()));
            assertEquals(seed.size(), child.seedLength());
            assertEquals(2, child.deriveMessages().size());
        }
    }
    @Test void stopsReleaseFileLocksAndPreserveHistoryForReplacementProvider() throws Exception {
        var services = new HarnessServices();
        try (var manager = new PluginManager(new InMemoryToolRegistry(), new ToolExecutionListenerRegistry(),
                new ToolInterceptorRegistry(), new ModelContextRegistry(), new AgentRegistry(), services)) {
            manager.start(new JsonlSessionStoragePlugin(root));
            var repository = services.require(RuntimeServices.SESSIONS);
            String id = UUID.randomUUID().toString();
            assertFalse(repository.exists(id));
            assertFalse(Files.exists(root.resolve(id)));
            var session = SessionLog.open(id, repository);
            session.append(new SessionEventData.UserMessage(new Message.User("user", List.of(new TextBlock("retained")), new MessageSource.User())));
            var children = services.require(RuntimeServices.CHILD_SESSIONS);
            String childId = UUID.randomUUID().toString(), taskId = UUID.randomUUID().toString();
            var child = SessionLog.open(childId, children);
            child.append(new SessionEventData.SubagentLinked(taskId, id, childId, "correctness", 1, List.of("skill")));
            child.append(new SessionEventData.SubagentState(taskId, "completed", "answer", null));
            child.append(new SessionEventData.SubagentNotified(taskId));
            var resultJson = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("correct", true);
            child.append(new SessionEventData.SubagentOutputRequested(taskId, new com.fasterxml.jackson.databind.ObjectMapper().readTree("{\"type\":\"object\"}")));
            child.append(new SessionEventData.SubagentStructuredResult(taskId, resultJson));
            assertTrue(repository.exists(id));
            assertEquals(1, repository.history(0, 50).sessions().size());
            manager.stop("session-jsonl");
            assertThrows(IllegalStateException.class, () -> repository.load(id));
            assertThrows(IllegalStateException.class, () -> children.load(childId));
            assertThrows(IllegalStateException.class, () -> services.require(RuntimeServices.SESSIONS));
            manager.start(new JsonlSessionStoragePlugin(root));
            var replacement = services.require(RuntimeServices.SESSIONS);
            assertEquals(1, replacement.load(id).size());
            assertEquals(1, replacement.history(0, 50).sessions().size());
            var restoredChild = services.require(RuntimeServices.CHILD_SESSIONS).load(childId);
            assertEquals(5, restoredChild.size());
            assertInstanceOf(SessionEventData.SubagentLinked.class, restoredChild.get(0).data());
            assertEquals("answer", ((SessionEventData.SubagentState) restoredChild.get(1).data()).result());
            assertTrue(((SessionEventData.SubagentStructuredResult) restoredChild.get(4).data()).value().get("correct").asBoolean());
            replacement.delete(id);
            assertFalse(replacement.exists(id));
        }
    }
}
