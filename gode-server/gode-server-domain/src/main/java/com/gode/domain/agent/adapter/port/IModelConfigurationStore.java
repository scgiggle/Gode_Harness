package com.gode.domain.agent.adapter.port;

import com.gode.domain.agent.model.valobj.llm.ModelConfiguration;
import java.io.IOException;
import java.util.Optional;

public interface IModelConfigurationStore {
    Optional<ModelConfiguration> load() throws IOException;
    void save(ModelConfiguration configuration) throws IOException;
}
