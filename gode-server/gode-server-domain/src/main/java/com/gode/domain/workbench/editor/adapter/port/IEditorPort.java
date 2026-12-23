package com.gode.domain.workbench.editor.adapter.port;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import java.util.concurrent.CompletionStage;

/** 仅访问本轮桌面中的当前代码编辑器，不接受任意文件路径。 */
public interface IEditorPort {
    CompletionStage<JsonNode> request(String sessionId, String operation, JsonNode arguments, CancellationToken cancellation);
}
