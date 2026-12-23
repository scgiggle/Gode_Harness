package com.gode.infrastructure.adapter.learning.mistake;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gode.domain.learning.mistake.adapter.repository.IMistakeBookRepository;
import com.gode.domain.learning.mistake.model.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** 独立学习数据库；主记录及复盘通过事务写入，删除通过外键级联。 */
public final class H2MistakeBookRepository implements IMistakeBookRepository {
    private final String url;
    private final ObjectMapper json;
    public H2MistakeBookRepository(Path directory, ObjectMapper json) throws Exception {
        Files.createDirectories(directory); this.json = json;
        url = "jdbc:h2:file:" + directory.resolve("mistakes").toAbsolutePath().toString().replace('\\', '/') + ";DB_CLOSE_ON_EXIT=FALSE";
        try (Connection db = connect(); Statement sql = db.createStatement()) {
            sql.execute("CREATE TABLE IF NOT EXISTS mistake_entry(id VARCHAR(36) PRIMARY KEY, owner VARCHAR(260) NOT NULL, slug VARCHAR(180) NOT NULL, status VARCHAR(20) NOT NULL, search_text VARCHAR(6000) NOT NULL, updated_at VARCHAR(40) NOT NULL, payload CLOB NOT NULL, UNIQUE(owner,slug))");
            sql.execute("CREATE INDEX IF NOT EXISTS mistake_owner_updated ON mistake_entry(owner,updated_at)");
            sql.execute("CREATE TABLE IF NOT EXISTS mistake_review(id VARCHAR(36) PRIMARY KEY, mistake_id VARCHAR(36) NOT NULL REFERENCES mistake_entry(id) ON DELETE CASCADE, source_id VARCHAR(160) NOT NULL, created_at VARCHAR(40) NOT NULL, payload CLOB NOT NULL, UNIQUE(mistake_id,source_id))");
        }
    }
    private Connection connect() throws SQLException { return DriverManager.getConnection(url, "sa", ""); }
    @Override public Optional<MistakeEntry> find(String owner, String id) { return findEntry("owner=? AND id=?", owner, id); }
    @Override public Optional<MistakeEntry> findByProblem(String owner, String slug) { return findEntry("owner=? AND slug=?", owner, slug); }
    private Optional<MistakeEntry> findEntry(String where, String owner, String key) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement("SELECT payload FROM mistake_entry WHERE " + where)) {
            sql.setString(1, owner); sql.setString(2, key);
            try (ResultSet rows = sql.executeQuery()) { return rows.next() ? Optional.of(json.readValue(rows.getString(1), MistakeEntry.class)) : Optional.empty(); }
        } catch (Exception failure) { throw problem(failure); }
    }
    @Override public Optional<MistakeReview> findReview(String owner, String sourceId) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement("SELECT r.payload FROM mistake_review r JOIN mistake_entry e ON e.id=r.mistake_id WHERE e.owner=? AND r.source_id=?")) {
            sql.setString(1, owner); sql.setString(2, sourceId);
            try (ResultSet rows = sql.executeQuery()) { return rows.next() ? Optional.of(json.readValue(rows.getString(1), MistakeReview.class)) : Optional.empty(); }
        } catch (Exception failure) { throw problem(failure); }
    }
    @Override public MistakePage page(String owner, String status, String keyword, int offset, int limit) {
        // 旧复习中记录与待复习记录合并筛选，状态列与 JSON 正文读取保持一致。
        String where = "owner=? AND (?='' OR CASE WHEN status='reviewing' THEN 'pending' ELSE status END=?) AND POSITION(? IN search_text)>0";
        try (Connection db = connect(); PreparedStatement count = db.prepareStatement("SELECT COUNT(*) FROM mistake_entry WHERE " + where);
                PreparedStatement query = db.prepareStatement("SELECT payload FROM mistake_entry WHERE " + where + " ORDER BY updated_at DESC,id DESC LIMIT ? OFFSET ?")) {
            for (PreparedStatement sql : List.of(count, query)) {
                sql.setString(1, owner); sql.setString(2, status); sql.setString(3, status); sql.setString(4, keyword.toLowerCase(Locale.ROOT));
            }
            long total; try (ResultSet row = count.executeQuery()) { row.next(); total = row.getLong(1); }
            query.setInt(5, limit); query.setInt(6, offset); List<MistakeEntry> rows = new ArrayList<>();
            try (ResultSet result = query.executeQuery()) { while (result.next()) rows.add(json.readValue(result.getString(1), MistakeEntry.class)); }
            return new MistakePage(rows, total, offset + rows.size(), offset + rows.size() < total);
        } catch (Exception failure) { throw problem(failure); }
    }
    @Override public MistakeDetail detail(String owner, String id, int offset, int limit) {
        MistakeEntry entry = find(owner, id).orElseThrow(() -> new IllegalArgumentException("错题不存在"));
        try (Connection db = connect(); PreparedStatement count = db.prepareStatement("SELECT COUNT(*) FROM mistake_review WHERE mistake_id=?");
                PreparedStatement query = db.prepareStatement("SELECT payload FROM mistake_review WHERE mistake_id=? ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?")) {
            count.setString(1, id); long total; try (ResultSet row = count.executeQuery()) { row.next(); total = row.getLong(1); }
            query.setString(1, id); query.setInt(2, limit); query.setInt(3, offset); List<MistakeReview> rows = new ArrayList<>();
            try (ResultSet result = query.executeQuery()) { while (result.next()) rows.add(json.readValue(result.getString(1), MistakeReview.class)); }
            return new MistakeDetail(entry, rows, total, offset + rows.size(), offset + rows.size() < total);
        } catch (Exception failure) { throw problem(failure); }
    }
    @Override public void save(MistakeEntry entry, MistakeReview review) {
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            try {
                writeEntry(db, entry);
                try (PreparedStatement sql = db.prepareStatement("INSERT INTO mistake_review(id,mistake_id,source_id,created_at,payload) VALUES(?,?,?,?,?)")) {
                    sql.setString(1, review.id()); sql.setString(2, entry.id()); sql.setString(3, review.sourceId());
                    sql.setString(4, review.createdAt()); sql.setString(5, json.writeValueAsString(review)); sql.executeUpdate();
                }
                db.commit();
            } catch (Exception failure) { db.rollback(); throw failure; }
        } catch (Exception failure) { throw problem(failure); }
    }
    @Override public void update(MistakeEntry entry) {
        try (Connection db = connect()) { writeEntry(db, entry); } catch (Exception failure) { throw problem(failure); }
    }
    private void writeEntry(Connection db, MistakeEntry entry) throws Exception {
        try (PreparedStatement sql = db.prepareStatement("MERGE INTO mistake_entry(id,owner,slug,status,search_text,updated_at,payload) KEY(id) VALUES(?,?,?,?,?,?,?)")) {
            sql.setString(1, entry.id()); sql.setString(2, entry.owner()); sql.setString(3, entry.problemSlug()); sql.setString(4, entry.status());
            sql.setString(5, (entry.problemId() + " " + entry.title() + " " + entry.problemSlug() + " " + String.join(" ", entry.tags()) + " " + entry.errorSummary()).toLowerCase(Locale.ROOT));
            sql.setString(6, entry.updatedAt()); sql.setString(7, json.writeValueAsString(entry)); sql.executeUpdate();
        }
    }
    @Override public void delete(String owner, String id) {
        try (Connection db = connect(); PreparedStatement sql = db.prepareStatement("DELETE FROM mistake_entry WHERE owner=? AND id=?")) {
            sql.setString(1, owner); sql.setString(2, id);
            if (sql.executeUpdate() != 1) throw new IllegalArgumentException("错题不存在或已删除");
        } catch (SQLException failure) { throw problem(failure); }
    }
    private static IllegalStateException problem(Exception cause) { return new IllegalStateException("错题本数据库操作失败，请检查学习数据目录是否被占用", cause); }
}
