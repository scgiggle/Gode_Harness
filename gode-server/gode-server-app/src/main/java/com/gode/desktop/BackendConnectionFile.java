package com.gode.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;

/** 启动成功后发布本机桥接信息；不包含模型 Key，退出时仅撤销自己的信息。 */
public final class BackendConnectionFile implements AutoCloseable {
    private final Path path;
    private final String token;
    private final ObjectMapper json;

    public BackendConnectionFile(Path path, String token, int chatPort, int catalogPort, ObjectMapper json) throws IOException {
        this.path = path;
        this.token = token;
        this.json = json;
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "backend-", ".tmp");
        try {
            if (Files.getFileStore(temporary).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"));
            json.writeValue(temporary.toFile(), Map.of("service", "gode-desktop-backend", "chatPort", chatPort,
                    "catalogPort", catalogPort, "token", token));
            try { Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException ignored) { Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    @Override public void close() throws IOException {
        if (Files.exists(path) && token.equals(json.readTree(path.toFile()).path("token").asText()))
            Files.deleteIfExists(path);
    }
}
