package com.gode.infrastructure.adapter.session;

import com.gode.domain.agent.model.valobj.context.ProblemContextInput;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.session.*;
import com.gode.domain.agent.model.valobj.runtime.AgentInput;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.context.problem.ProblemContextJournal;
import com.gode.domain.agent.service.runtime.session.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ProblemContextPersistenceTest {
    @TempDir Path root;
    AgentInput input(String id, String code) {
        return new AgentInput(new Message.User(id, List.of(new TextBlock("question")), new MessageSource.User()),
                new ProblemContextInput(new ProblemContextInput.Problem("two-sum", "完整题目"), true,
                        new ProblemContextInput.Code("java", code)));
    }
    @Test void physicalJsonlReopenRetainsSnapshotsReferencesAndPendingInput() {
        String id = UUID.randomUUID().toString();
        try (var store = new JsonlSessionLogStore(root)) {
            var log = SessionLog.open(id, store); log.appendBatch(ProblemContextJournal.inputs(log, List.of(input("first", "v1"))));
            new SessionInbox(log).append(input("pending", "v2"));
        }
        try (var store = new JsonlSessionLogStore(root)) {
            var log = SessionLog.open(id, store);
            int size = log.events().size();
            ProblemContextJournal.ensureVisible(log, new CancellationSource().token());
            assertEquals(size, log.events().size(), "恢复后完整资料仍可见，不重新注入");
            assertEquals(1, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSelected).count());
            var inbox = new SessionInbox(log); assertEquals(1, inbox.claim().size());
            log.appendBatch(ProblemContextJournal.inputs(log, List.of(input("next", "v2"))));
            assertEquals(3, log.events().stream().filter(e -> e.data() instanceof SessionEventData.ProblemContextSaved).count());
            assertEquals(1, log.deriveMessages().stream().flatMap(m -> m.content().stream())
                    .filter(TextBlock.class::isInstance).map(TextBlock.class::cast).filter(t -> t.text().contains("：\nv2")).count());
        }
    }
    @Test void codecRejectsCorruptSnapshotHashesAndRoundTripsNullSelections() throws Exception {
        var codec = new SessionEventJsonCodec(); var log = new SessionLog("s");
        var empty = new AgentInput(new Message.User("u", List.of(new TextBlock("q")), new MessageSource.User()),
                new ProblemContextInput(null, false, null));
        log.appendBatch(ProblemContextJournal.inputs(log, List.of(empty)));
        assertEquals(log.events(), codec.decodeBatch(codec.encodeBatch(log.events())));
        assertThrows(IllegalArgumentException.class, () -> new SessionEventData.ProblemContextSaved("0".repeat(64), "bad"));
    }
}
