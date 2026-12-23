package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.llm.GenerateOptions;
import com.gode.domain.agent.model.valobj.llm.StreamChunk;

import java.util.concurrent.Flow;

/**
 * Loop 使用的模型运行接口。
 * 具体实现负责模型协议转换、网络请求和流式数据转换。
 */
@FunctionalInterface
public interface ILlmRuntimePort {
    /** 显式转发单次调用观察；保留函数式接口和原有适配器的兼容性。 */
    default Flow.Publisher<StreamChunk> stream(GenerateOptions request, CancellationToken cancellation,
            IRuntimeTelemetry.Operation observation) {
        observation.modelRequest(request);
        return stream(request, cancellation);
    }

    /**
     * 创建一次模型调用的数据流。
     * 请求在订阅后启动，按订阅者的需求发送分片。
     *
     * <p>实现方需要响应取消信号并取消底层请求，在操作结束时解除取消回调，
     * 将可识别的模型失败转换为 Finish(Error)。完整消费的流以一个 Finish
     * 分片结束，随后 onComplete。订阅者取消订阅后，不再向它发送分片。</p>
     *
     * @param request      模型请求
     * @param cancellation 本次操作的取消信号
     * @return 模型分片发布者
     */
    Flow.Publisher<StreamChunk> stream(
            GenerateOptions request,
            CancellationToken cancellation
    );
}
