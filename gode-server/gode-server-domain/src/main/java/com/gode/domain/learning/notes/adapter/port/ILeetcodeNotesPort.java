package com.gode.domain.learning.notes.adapter.port;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import java.util.concurrent.CompletionStage;

/** 个人笔记外部接口。登录凭据由桌面端持有，领域层只提交笔记操作。 */
public interface ILeetcodeNotesPort {
    CompletionStage<JsonNode> request(String sessionId, JsonNode arguments, CancellationToken cancellation);
}
