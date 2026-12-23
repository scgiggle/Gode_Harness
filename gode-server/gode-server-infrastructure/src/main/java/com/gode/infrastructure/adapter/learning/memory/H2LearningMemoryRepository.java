package com.gode.infrastructure.adapter.learning.memory;

import com.gode.domain.learning.memory.adapter.repository.ILearningMemoryRepository;
import com.gode.domain.learning.memory.model.LearningMemory;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 与错题本同处 learning 目录，按账号隔离；最多保留最近 200 条明确记忆。 */
public final class H2LearningMemoryRepository implements ILearningMemoryRepository {
    private final String url;
    public H2LearningMemoryRepository(Path directory) throws Exception {
        Files.createDirectories(directory);
        url = "jdbc:h2:file:" + directory.resolve("memory").toAbsolutePath().toString().replace('\\', '/') + ";DB_CLOSE_ON_EXIT=FALSE";
        try (var db = connect(); var sql = db.createStatement()) {
            sql.execute("CREATE TABLE IF NOT EXISTS learning_memory(owner VARCHAR(260), id VARCHAR(36), type VARCHAR(40) NOT NULL, content VARCHAR(240) NOT NULL, session_id VARCHAR(64) NOT NULL, updated_at VARCHAR(40) NOT NULL, PRIMARY KEY(owner,id))");
        }
    }
    private Connection connect() throws SQLException { return DriverManager.getConnection(url, "sa", ""); }
    public List<LearningMemory> list(String owner) {
        try (var db = connect(); var sql = db.prepareStatement("SELECT * FROM learning_memory WHERE owner=? ORDER BY updated_at DESC,id DESC LIMIT 200")) {
            sql.setString(1, owner); List<LearningMemory> result = new ArrayList<>();
            try (var rows = sql.executeQuery()) { while (rows.next()) result.add(new LearningMemory(rows.getString("id"), rows.getString("type"), rows.getString("content"), rows.getString("session_id"), rows.getString("updated_at"))); }
            return List.copyOf(result);
        } catch (SQLException e) { throw new IllegalStateException("学习记忆读取失败", e); }
    }
    public synchronized void save(String owner, LearningMemory m) {
        try (var db = connect()) {
            db.setAutoCommit(false);
            try (var sql = db.prepareStatement("MERGE INTO learning_memory KEY(owner,id) VALUES(?,?,?,?,?,?)");
                    var trim = db.prepareStatement("DELETE FROM learning_memory WHERE owner=? AND id NOT IN (SELECT id FROM learning_memory WHERE owner=? ORDER BY updated_at DESC,id DESC LIMIT 200)")) {
                sql.setString(1, owner); sql.setString(2, m.id()); sql.setString(3, m.type()); sql.setString(4, m.content()); sql.setString(5, m.sessionId()); sql.setString(6, m.updatedAt()); sql.executeUpdate();
                trim.setString(1, owner); trim.setString(2, owner); trim.executeUpdate(); db.commit();
            } catch (SQLException e) { db.rollback(); throw e; }
        } catch (SQLException e) { throw new IllegalStateException("学习记忆保存失败", e); }
    }
    public void delete(String owner, String id) { remove("DELETE FROM learning_memory WHERE owner=? AND id=?", owner, id); }
    public void clear(String owner) { remove("DELETE FROM learning_memory WHERE owner=?", owner, null); }
    private void remove(String query, String owner, String id) {
        try (var db = connect(); var sql = db.prepareStatement(query)) {
            sql.setString(1, owner); if (id != null) sql.setString(2, id); sql.executeUpdate();
        } catch (SQLException e) { throw new IllegalStateException("学习记忆删除失败", e); }
    }
}
