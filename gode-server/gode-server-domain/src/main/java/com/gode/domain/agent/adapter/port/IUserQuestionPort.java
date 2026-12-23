package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.interaction.*;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import java.util.List;
import java.util.concurrent.CompletionStage;

/** 工具提出问题，由当前会话的人类交互提供方回答。 */
public interface IUserQuestionPort {
    CompletionStage<UserQuestionAnswer> ask(String callId, List<UserQuestionRequest.Item> questions,
            ToolExecutionContext context, CancellationToken cancellation);
}
