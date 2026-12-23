package com.gode.domain.agent.model.valobj.tool.intercept;

import com.fasterxml.jackson.databind.JsonNode;
import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.model.valobj.llm.ToolCallBlock;
import com.gode.domain.agent.model.valobj.tool.ToolExecutionContext;
import java.util.Objects;

/** 单次调用的只读身份与参数快照；拦截器不能修改已经记录的调用参数。 */
public final class ToolInvocation {
    private final ToolCallBlock call;
    private final JsonNode arguments;
    private final ToolExecutionContext context;
    private final CancellationToken cancellation;

    public ToolInvocation(ToolCallBlock call, JsonNode arguments,
            ToolExecutionContext context, CancellationToken cancellation) {
        this.call = Objects.requireNonNull(call, "call");
        this.arguments = Objects.requireNonNull(arguments, "arguments").deepCopy();
        this.context = Objects.requireNonNull(context, "context");
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
    }

    public ToolCallBlock call() { return call; }
    public String name() { return call.name(); }
    public JsonNode arguments() { return arguments.deepCopy(); }
    public ToolExecutionContext context() { return context; }
    public CancellationToken cancellation() { return cancellation; }
}
