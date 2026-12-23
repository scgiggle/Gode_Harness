package com.gode.domain.agent.model.valobj.runtime;

import com.gode.domain.agent.model.valobj.context.ProblemContextInput;
import com.gode.domain.agent.model.valobj.llm.*;
import java.util.*;

/** 执行输入与附带资料分离；problemContext 为 null 时沿用普通消息协议。 */
public record AgentInput(Message.User message, ProblemContextInput problemContext) {
    public AgentInput { Objects.requireNonNull(message); }
    public AgentInput(Message.User message) { this(message, null); }

    /** 其他 Loop 尚未接入快照协议时，保留完整资料，不静默丢失输入。 */
    public Message.User legacyMessage() {
        if (problemContext == null || problemContext.problem() == null) return message;
        var blocks = new ArrayList<ContentBlock>(message.content());
        String text = problemContext.problemText();
        if (problemContext.includeCode()) text += "\n\n" + problemContext.codeText();
        blocks.add(new TextBlock("\n<problem-context>\n" + text + "\n</problem-context>"));
        return new Message.User(message.id(), blocks, message.source());
    }
}
