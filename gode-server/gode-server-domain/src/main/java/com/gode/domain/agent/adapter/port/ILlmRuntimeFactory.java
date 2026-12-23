package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.llm.LlmRuntimeOptions;
import java.util.List;

/** 模型协议提供方：地址规范化、适配器创建和模型发现均由同一个插件实现。 */
public interface ILlmRuntimeFactory {
    String provider();
    String normalizeEndpoint(String input);
    ILlmRuntimePort create(LlmRuntimeOptions options);
    List<String> models(LlmRuntimeOptions options) throws Exception;
}
