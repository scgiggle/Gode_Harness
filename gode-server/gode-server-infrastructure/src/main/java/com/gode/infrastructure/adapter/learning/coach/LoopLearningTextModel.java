package com.gode.infrastructure.adapter.learning.coach;

import com.gode.domain.learning.coach.adapter.port.ILearningTextModel;
import com.gode.domain.agent.adapter.port.ILlmRuntimePort;
import com.gode.domain.agent.model.valobj.llm.*;
import com.gode.domain.agent.model.valobj.runtime.AgentOptions;
import com.gode.domain.agent.service.runtime.cancel.CancellationSource;
import com.gode.domain.agent.service.runtime.llm.LlmStreamSubscriber;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** 复用当前模型配置和协议适配器；有限并发、截止时间，始终不赋予工具。 */
public final class LoopLearningTextModel implements ILearningTextModel {
    private final Supplier<ILlmRuntimePort> runtime;
    private final Supplier<AgentOptions> options;
    private final Semaphore permits = new Semaphore(2);
    public LoopLearningTextModel(Supplier<ILlmRuntimePort> runtime, Supplier<AgentOptions> options) { this.runtime = runtime; this.options = options; }
    @Override public String generate(String instruction, String evidence, int maxTokens) {
        return generate(instruction, evidence, maxTokens, false);
    }
    @Override public String generateQuick(String instruction, String evidence, int maxTokens) {
        return generate(instruction, evidence, maxTokens, true);
    }
    private String generate(String instruction, String evidence, int maxTokens, boolean quick) {
        if (!permits.tryAcquire()) throw new IllegalStateException("学习助手忙碌，请稍后重试");
        var cancellation = new CancellationSource();
        try {
            var o = options.get();
            var request = new GenerateOptions(o.provider(), o.model(), quick ? quickReasoning(o) : o.reasoningEffort(), List.of(
                    new Message.System(UUID.randomUUID().toString(), List.of(new TextBlock(instruction)), new MessageSource.SystemPrompt()),
                    new Message.User(UUID.randomUUID().toString(), List.of(new TextBlock(evidence)), new MessageSource.User())),
                    List.of(), null, maxTokens, List.of(), null);
            var subscriber = new LlmStreamSubscriber(cancellation.token());
            subscriber.subscribeTo(runtime.get().stream(request, cancellation.token()));
            var result = subscriber.result().toCompletableFuture().get(40, TimeUnit.SECONDS);
            if (!(result.finish() instanceof FinishReason.Stop)) throw new IllegalStateException("模型未完整返回学习建议，请重试");
            String text = result.content().stream().filter(b -> b instanceof TextBlock).map(b -> ((TextBlock)b).text()).collect(java.util.stream.Collectors.joining());
            if (text.isBlank() || text.length() > 60000) throw new IllegalStateException("学习建议格式异常");
            return text;
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("学习请求已取消"); }
        catch (TimeoutException e) { throw new IllegalStateException("学习建议生成超时，可稍后重试"); }
        catch (ExecutionException e) { throw new IllegalStateException("学习建议生成失败，请检查模型连接"); }
        finally { cancellation.cancel(); permits.release(); }
    }
    private static String quickReasoning(AgentOptions options) {
        String configured = options.reasoningEffort();
        if (Set.of("medium", "high", "xhigh").contains(Objects.toString(configured, ""))) return "low";
        // 常见推理模型省略参数时仍可能默认深度思考；普通兼容模型不添加此参数。
        String name = options.model().toLowerCase(Locale.ROOT);
        if (configured == null && !name.contains("chat")
                && (name.matches("gpt-[56](?:[.-].*)?") || name.matches("o[34](?:-.*)?"))) return "low";
        return configured;
    }
}
