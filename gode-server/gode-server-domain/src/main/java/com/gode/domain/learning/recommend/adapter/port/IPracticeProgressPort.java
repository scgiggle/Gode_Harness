package com.gode.domain.learning.recommend.adapter.port;

import com.gode.domain.agent.adapter.port.CancellationToken;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;

/** 只读取本轮可信桌面账号的进度快照，不由模型指定账号，不触发全量同步。 */
@FunctionalInterface
public interface IPracticeProgressPort {
    record Snapshot(boolean signedIn, boolean complete, String updatedAt, Map<String, String> statuses) {
        public Snapshot { statuses = Map.copyOf(statuses); }
        public static Snapshot unknown() { return new Snapshot(false, false, null, Map.of()); }
    }

    CompletionStage<Snapshot> read(String sessionId, List<String> problemSlugs, CancellationToken cancellation);
}
