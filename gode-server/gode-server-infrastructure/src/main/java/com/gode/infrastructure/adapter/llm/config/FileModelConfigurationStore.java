package com.gode.infrastructure.adapter.llm.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.agent.adapter.port.IModelConfigurationStore;
import com.gode.domain.agent.model.valobj.llm.ModelConfiguration;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;

/** 原子替换配置文件，写入失败时保留原配置。 */
public final class FileModelConfigurationStore implements IModelConfigurationStore {
    private final Path file;
    private final ObjectMapper json;
    public FileModelConfigurationStore(Path file, ObjectMapper json) {
        this.file = file;
        this.json = json;
    }
    public Optional<ModelConfiguration> load() throws IOException {
        if (!Files.exists(file)) return Optional.empty();
        if (Files.size(file) > 65536) throw new IOException("模型配置文件过大");
        return Optional.of(json.readValue(Files.readAllBytes(file), ModelConfiguration.class));
    }
    public void save(ModelConfiguration configuration) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), ".model-", ".tmp");
        try {
            if (Files.getFileStore(temporary).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
            Files.write(temporary, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(configuration));
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temporary); }
    }
}
