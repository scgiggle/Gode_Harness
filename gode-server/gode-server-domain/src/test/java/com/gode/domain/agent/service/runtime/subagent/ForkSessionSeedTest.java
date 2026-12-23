package com.gode.domain.agent.service.runtime.subagent;

import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.service.runtime.session.*;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ForkSessionSeedTest {
    @Test void preservesReplacementsAndExcludesCurrentUnbalancedToolGroup() {
        var parent = new SessionLog(UUID.randomUUID().toString());
        parent.append(new SessionEventData.TurnStart(1));
        var user = parent.append(new SessionEventData.UserMessage(SubagentServiceTest.user("old-code")));
        var call = new ToolCallBlock("old-call", "read_editor", "{}");
        parent.append(new SessionEventData.AssistantMessage(1, 1,
                new Message.Assistant("old-answer", List.of(call), new MessageSource.Model("fake", "fake")), false));
        var result = parent.append(new SessionEventData.ToolResult(1, 1,
                new Message.ToolResult("old-result", List.of(new TextBlock("old-code-result")), new MessageSource.Tool("read_editor"), call.id(), false)));
        parent.append(new SessionEventData.UserMessage(SubagentServiceTest.user("compacted-summary")),
                new SurfaceOp.Replace(user.seq(), result.seq()));
        parent.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        var completed = parent.events();
        parent.append(new SessionEventData.TurnStart(2));
        parent.append(new SessionEventData.UserMessage(SubagentServiceTest.user("not-completed")));
        parent.append(new SessionEventData.AssistantMessage(2, 1,
                new Message.Assistant("new-answer", List.of(new ToolCallBlock("unfinished", "fork_agent", "{}")),
                        new MessageSource.Model("fake", "fake")), false));

        var seed = ForkSessionSeed.capture(parent);
        assertEquals(completed, seed);
        var store = new SubagentServiceTest.MemoryStore();
        String childId = UUID.randomUUID().toString();
        var child = SessionLog.open(childId, store);
        child.seed(seed);
        assertEquals(seed, store.load(childId));
        assertEquals(List.of("compacted-summary"), child.deriveMessages().stream()
                .flatMap(m -> m.content().stream()).map(b -> ((TextBlock) b).text()).toList());
        assertEquals(child.deriveMessages(), SessionLog.open(childId, store).deriveMessages());
        parent.append(new SessionEventData.ToolResult(2, 1,
                new Message.ToolResult("later", List.of(new TextBlock("later-parent-data")), new MessageSource.Tool("fork_agent"), "unfinished", false)));
        assertEquals(completed, child.events());
        assertThrows(IllegalStateException.class, () -> child.seed(seed));
    }

    @Test void invalidOrFailedSeedIsNotPublished() {
        var store = new SubagentServiceTest.MemoryStore();
        var child = SessionLog.open(UUID.randomUUID().toString(), store);
        var invalid = new SessionEvent(1, Instant.now(), new SessionEventData.TurnStart(1));
        assertThrows(IllegalArgumentException.class, () -> child.seed(List.of(invalid)));
        assertEquals(0, child.size()); assertFalse(store.exists(child.sessionId()));
        store.failAppend = true;
        var valid = new SessionEvent(0, Instant.now(), new SessionEventData.TurnStart(1));
        assertThrows(IllegalStateException.class, () -> child.seed(List.of(valid)));
        assertEquals(0, child.size()); assertFalse(store.exists(child.sessionId()));
        assertThrows(IllegalStateException.class, child::assertWritable);
    }

    @Test void inheritedQueuedInputDoesNotBecomeChildWork() {
        var parent = new SessionLog(UUID.randomUUID().toString());
        parent.append(new SessionEventData.TurnStart(1));
        parent.append(new SessionEventData.InboxQueued(SubagentServiceTest.user("PARENT_ONLY_PENDING_INPUT")));
        parent.append(new SessionEventData.TurnEnd(1, new TurnEndReason.Completed()));
        var child = new SessionLog(UUID.randomUUID().toString());
        var seed = ForkSessionSeed.capture(parent); child.seed(seed);
        child.append(new SessionEventData.SubagentForked(UUID.randomUUID().toString(), parent.sessionId(), child.sessionId(), seed.size()));
        var inbox = new SessionInbox(child);
        assertFalse(inbox.hasPending());
        var input = SubagentServiceTest.user("CHILD_ONLY_INPUT"); inbox.append(input);
        assertEquals(List.of(input), inbox.claim());
        assertFalse(new SessionInbox(child).hasPending());
    }
}
