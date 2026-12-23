package com.gode.infrastructure.adapter.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.catalog.model.CatalogProblem.Detail;
import com.gode.domain.catalog.model.CatalogProblem.Snapshot;
import com.gode.domain.catalog.port.ProblemCatalogStore;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;

public final class H2ProblemCatalogStore implements ProblemCatalogStore {
    private final String url;
    private final ObjectMapper json;
    public H2ProblemCatalogStore(Path directory, ObjectMapper json) throws Exception {
        Files.createDirectories(directory);
        this.json = json;
        url = "jdbc:h2:file:" + directory.resolve("leetcode").toAbsolutePath().toString().replace('\\', '/') + ";DB_CLOSE_ON_EXIT=FALSE";
        try (Connection db = connect(); Statement sql = db.createStatement()) {
            sql.execute("CREATE TABLE IF NOT EXISTS catalog_snapshot (id INT PRIMARY KEY, payload CLOB NOT NULL)");
            sql.execute("CREATE TABLE IF NOT EXISTS catalog_detail (slug VARCHAR(180) PRIMARY KEY, payload CLOB NOT NULL, cached_at BIGINT NOT NULL)");
        }
    }
    private Connection connect() throws SQLException { return DriverManager.getConnection(url, "sa", ""); }
    @Override public Snapshot load() {
        try (Connection db = connect(); Statement query = db.createStatement(); ResultSet rows = query.executeQuery("SELECT payload FROM catalog_snapshot WHERE id=1")) {
            return rows.next() ? json.readValue(rows.getString(1), Snapshot.class) : new Snapshot(List.of(), null);
        } catch (Exception e) { throw new IllegalStateException("读取题库数据库失败", e); }
    }
    @Override public void replace(Snapshot snapshot) {
        try (Connection db = connect(); PreparedStatement update = db.prepareStatement("MERGE INTO catalog_snapshot (id,payload) KEY(id) VALUES (1,?)")) {
            update.setString(1, json.writeValueAsString(snapshot));
            update.executeUpdate();
        } catch (Exception e) { throw new IllegalStateException("保存题库数据库失败", e); }
    }
    @Override public Optional<Detail> findDetail(String slug) {
        try (Connection db = connect(); PreparedStatement query = db.prepareStatement("SELECT payload FROM catalog_detail WHERE slug=? AND cached_at>?")) {
            query.setString(1, slug);
            query.setLong(2, System.currentTimeMillis() - Duration.ofDays(7).toMillis());
            try (ResultSet rows = query.executeQuery()) { return rows.next() ? Optional.of(json.readValue(rows.getString(1), Detail.class)) : Optional.empty(); }
        } catch (Exception e) { throw new IllegalStateException("读取题目详情失败", e); }
    }
    @Override public void saveDetail(Detail detail) {
        try (Connection db = connect(); PreparedStatement update = db.prepareStatement("MERGE INTO catalog_detail (slug,payload,cached_at) KEY(slug) VALUES (?,?,?)")) {
            update.setString(1, detail.slug());
            update.setString(2, json.writeValueAsString(detail));
            update.setLong(3, System.currentTimeMillis());
            update.executeUpdate();
        } catch (Exception e) { throw new IllegalStateException("保存题目详情失败", e); }
    }
}
