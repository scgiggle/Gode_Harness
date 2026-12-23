package com.gode.domain.agent.service.runtime.context;

import com.gode.domain.agent.adapter.port.CancellationToken;
import com.gode.domain.agent.adapter.port.IContextSummarizerPort;
import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.adapter.port.IRuntimeTelemetry;
import com.gode.domain.agent.model.valobj.context.SummarizationInput;
import com.gode.domain.agent.model.valobj.context.SummaryResult;
import com.gode.domain.agent.model.valobj.llm.FinishReason;
import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.LlmCallResult;
import com.gode.domain.agent.model.valobj.llm.Message;
import com.gode.domain.agent.model.valobj.llm.MessageSource;
import com.gode.domain.agent.model.valobj.llm.TextBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * 通过一次独立的模型调用生成文本摘要，不执行工具或修改会话日志。
 * 模型配置显式传入；每次调用创建独立的流式收集器。
 */
public final class LlmContextSummarizer
        implements IContextSummarizerPort {

    /**
     * 放在历史消息之后，作为最后一条用户消息。
     * 不用它替换会话原有的系统提示词。
     */
    private static final String COMPACTION_INSTRUCTION = """
            You are acting as a compaction engine for this AI assistant.
            Condense the conversation ABOVE into a structured checkpoint
            that lets another model resume the work.

            Output exactly these Markdown sections, in this order.
            Use concise bullets. Write "(none)" for an empty section.

            ## Primary Request and Intent
            - The user's original and evolving goals.

            ## Key Technical Concepts
            - Technologies, frameworks, patterns, and conventions.

            ## Files and Code
            - Exact paths, important changes, signatures, and snippets.

            ## Errors and Fixes
            - Errors, resolutions, and related user feedback.

            ## Pending Jobs
            - Explicitly requested work that is not completed.

            ## Current Work
            - Precisely what was in progress.

            ## Next Step
            - The single next action aligned with the latest request.

            ## Critical Context
            - Decisions, constraints, preferences, and open questions.

            Rules:
            - Preserve exact paths, commands, identifiers, error strings,
              numeric values, and important code syntax.
            - Capture user corrections and explicit instructions faithfully.
            - Distinguish completed work from plans and unfinished work.
            - Do not invent facts.
            - Output only the checkpoint text.
            - Do not call tools or perform the pending tasks.
            - Do not mention this summarization request.
            - If a <compacted-summary> block already exists, treat it as
              a prior checkpoint. Merge still-valid facts with newer facts,
              remove stale information, and do not copy it verbatim.
            """;

    private final ILlmRuntimePort llm;

    private final String provider;

    private final String model;

    private final int maxTokens;

    private final String sessionId;


    public LlmContextSummarizer(
            ILlmRuntimePort llm,
            String provider,
            String model,
            int maxTokens,
            String sessionId
    ) {
        this.llm = Objects.requireNonNull(llm, "llm");

        requireText(provider, "provider");
        requireText(model, "model");

        if (maxTokens <= 0) {
            throw new IllegalArgumentException(
                    "maxTokens must be positive"
            );
        }

        if (sessionId != null) {
            requireText(sessionId, "sessionId");
        }

        this.provider = provider;
        this.model = model;
        this.maxTokens = maxTokens;
        this.sessionId = sessionId;
    }

    @Override
    public CompletionStage<SummaryResult> summarize(
            SummarizationInput input,
            CancellationToken cancellation
    ) {
        return summarize(input, cancellation, IRuntimeTelemetry.NOOP, IRuntimeTelemetry.NONE);
    }

    @Override public CompletionStage<SummaryResult> summarize(SummarizationInput input,
            CancellationToken cancellation, IRuntimeTelemetry telemetry, IRuntimeTelemetry.Operation parent) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(cancellation, "cancellation");

        try {
            cancellation.throwIfCancelled();

            // 1. 原来的系统头和旧历史，保持顺序不变。
            List<Message> messages =
                    new ArrayList<>(input.messages());

            // 2. 在末尾追加摘要指令。
            messages.add(
                    new Message.User(
                            UUID.randomUUID().toString(),
                            List.of(
                                    new TextBlock(COMPACTION_INSTRUCTION)
                            ),
                            new MessageSource.Context(
                                    "context-compaction"
                            )
                    )
            );

            // 3. 构造一次独立的模型请求。
            GenerateOptions request = new GenerateOptions(
                    provider,
                    model,
                    null,
                    messages,
                    input.tools(),
                    null,
                    maxTokens,
                    List.of(),
                    sessionId
            );

            // 4. 与普通聊天共用收集及观察入口；摘要的用量单独标记。
            return com.gode.domain.agent.service.runtime.telemetry.TelemetryLlmCall.collect(
                    llm, request, cancellation, chunk -> {}, telemetry, parent, "summary", 1).thenApply(result -> {
                cancellation.throwIfCancelled();

                return toSummaryResult(result);
            });
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    private SummaryResult toSummaryResult(
            LlmCallResult result
    ) {
        FinishReason finish = result.finish();

        if (finish instanceof FinishReason.Error error) {
            throw new IllegalStateException(
                    "Summarization failed ["
                            + error.failure().code()
                            + "]: "
                            + error.failure().message()
            );
        }

        if (finish instanceof FinishReason.Aborted aborted) {
            throw new CancellationException(
                    "Summarization aborted ["
                            + aborted.failure().code()
                            + "]: "
                            + aborted.failure().message()
            );
        }

        if (finish instanceof FinishReason.MaxTokens) {
            throw new IllegalStateException(
                    "Summarization reached the output token limit; "
                            + "checkpoint may be incomplete"
            );
        }

        // 与原版一样，只保留普通文本。
        // 不把思考内容、工具调用转换成摘要正文，也不执行工具。
        List<TextBlock> summary = result.content().stream()
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .toList();

        // SummaryResult 会拒绝空列表或全部为空白的文本。
        return new SummaryResult(
                summary,
                provider,
                model,
                maxTokens,
                result.usage()
        );
    }

    private static void requireText(
            String value,
            String name
    ) {
        Objects.requireNonNull(value, name);

        if (value.isBlank()) {
            throw new IllegalArgumentException(
                    name + " must not be blank"
            );
        }
    }
}
