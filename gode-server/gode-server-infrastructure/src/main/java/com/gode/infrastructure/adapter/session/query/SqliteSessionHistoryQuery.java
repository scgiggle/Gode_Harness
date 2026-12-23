package com.gode.infrastructure.adapter.session.query;

import com.gode.domain.agent.adapter.port.*;
import com.gode.infrastructure.adapter.session.SessionEventJsonCodec;
import org.sqlite.ProgressHandler;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;

/** 独立、可重建的 FTS5 派生库；原始日志只读。首次查询打开，按源版本事务性更新。 */
public final class SqliteSessionHistoryQuery implements ISessionHistoryQuery {
    private static final System.Logger LOG = System.getLogger(SqliteSessionHistoryQuery.class.getName());
    private static final int APPLICATION_ID = 0x47485351;
    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_HITS = 20;
    private final Path path;
    private final String sourceKey;
    private final ISessionHistorySource source;
    private final SessionEventJsonCodec codec = new SessionEventJsonCodec();
    private Connection db;
    private FileChannel lockChannel;
    private FileLock lease;
    private boolean closed;

    public SqliteSessionHistoryQuery(Path path, String sourceKey, ISessionHistorySource source) {
        this.path = Objects.requireNonNull(path).toAbsolutePath().normalize();
        this.sourceKey = Objects.requireNonNull(sourceKey);
        this.source = Objects.requireNonNull(source);
    }

    public Path path() { return path; }

    @Override
    public synchronized SearchResult search(String callerSessionId, String query, CancellationToken cancellation) {
        requireId(callerSessionId);
        String phrase = HistorySearchText.phrase(query);
        cancellation.throwIfCancelled();
        try {
            open();
            installCancellation(cancellation);
            int unreadable = reconcile(cancellation);
            List<Hit> hits = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            boolean more = false;
            try (var statement = db.prepareStatement("""
                    SELECT f.session_id, s.title, f.seq, f.type, f.time, f.content
                    FROM history_fts f JOIN history_sources s ON s.session_id=f.session_id
                    WHERE history_fts MATCH ? AND f.session_id <> ?
                    ORDER BY bm25(history_fts), f.time DESC, f.session_id, CAST(f.seq AS INTEGER)
                    """)) {
                statement.setString(1, phrase);
                statement.setString(2, callerSessionId);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        cancellation.throwIfCancelled();
                        String id = rows.getString(1);
                        if (!seen.add(id)) continue;
                        if (hits.size() == MAX_HITS) { more = true; break; }
                        hits.add(new Hit(id, rows.getString(2), rows.getLong(3), rows.getString(4), rows.getString(5),
                                HistorySearchText.excerpt(rows.getString(6), query)));
                    }
                }
            }
            cancellation.throwIfCancelled();
            return new SearchResult(hits, more, unreadable);
        } catch (SQLException | IOException failure) {
            cancellation.throwIfCancelled();
            throw new IllegalStateException("Cannot query derived history index", failure);
        } finally { clearCancellation(); }
    }

    @Override
    public synchronized EventRead readEvent(String callerSessionId, String targetSessionId, long seq, CancellationToken cancellation) {
        if (closed) throw new IllegalStateException("History service is closed");
        requireId(callerSessionId); requireId(targetSessionId);
        if (callerSessionId.equals(targetSessionId) || seq < 0) throw new IllegalArgumentException("Expected a prior session event");
        cancellation.throwIfCancelled();
        // 精确读取不依赖索引，损坏的派生库也不会影响源日志读取。
        var revision = source.listHistory(cancellation).stream().filter(item -> item.sessionId().equals(targetSessionId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("History event not found"));
        var snapshot = source.readHistory(revision, cancellation);
        if (seq >= snapshot.events().size()) throw new IllegalArgumentException("History event not found");
        try {
            String eventJson = codec.encodeEvent(snapshot.events().get(Math.toIntExact(seq)));
            cancellation.throwIfCancelled();
            return new EventRead(targetSessionId, HistoryDocuments.title(snapshot.events()), eventJson);
        } catch (IOException failure) { throw new IllegalStateException("Cannot encode history event", failure); }
    }

    /** 变化日志才解码；损坏或读取期间变化的日志撤出索引，下次查询重试，不返回旧缓存。 */
    private int reconcile(CancellationToken cancellation) throws SQLException {
        var revisions = source.listHistory(cancellation);
        Map<String, String> indexed = new HashMap<>();
        try (var statement = db.createStatement(); var rows = statement.executeQuery("SELECT session_id, revision FROM history_sources")) {
            while (rows.next()) indexed.put(rows.getString(1), rows.getString(2));
        }
        int unreadable = 0;
        db.setAutoCommit(false);
        try {
            for (var revision : revisions) {
                cancellation.throwIfCancelled();
                String previous = indexed.remove(revision.sessionId());
                if (revision.revision().equals(previous)) continue;
                deleteIndexed(revision.sessionId());
                ISessionHistorySource.Snapshot snapshot;
                try { snapshot = source.readHistory(revision, cancellation); }
                catch (CancellationException cancelled) { throw cancelled; }
                catch (RuntimeException unavailable) {
                    unreadable++;
                    LOG.log(System.Logger.Level.WARNING, "跳过不可读或变化中的历史会话: " + revision.sessionId(), unavailable);
                    continue;
                }
                try (var insert = db.prepareStatement("INSERT INTO history_sources(session_id,revision,title) VALUES(?,?,?)")) {
                    insert.setString(1, revision.sessionId()); insert.setString(2, revision.revision());
                    insert.setString(3, HistoryDocuments.title(snapshot.events())); insert.executeUpdate();
                }
                try (var insert = db.prepareStatement("INSERT INTO history_fts(session_id,seq,type,time,content,search_text) VALUES(?,?,?,?,?,?)")) {
                    for (var event : snapshot.events()) {
                        cancellation.throwIfCancelled();
                        String content = HistoryDocuments.content(event);
                        if (content.isBlank()) continue;
                        insert.setString(1, revision.sessionId()); insert.setLong(2, event.seq());
                        insert.setString(3, event.data().type()); insert.setString(4, event.time().toString());
                        insert.setString(5, content); insert.setString(6, HistorySearchText.indexed(content));
                        insert.executeUpdate();
                    }
                }
            }
            for (String removed : indexed.keySet()) { cancellation.throwIfCancelled(); deleteIndexed(removed); }
            cancellation.throwIfCancelled();
            db.commit();
        } catch (SQLException | RuntimeException failure) {
            // 取消时暂时解除 progress handler，让 rollback 可以完整结算。
            clearCancellation();
            try { db.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
            throw failure;
        } finally { db.setAutoCommit(true); }
        return unreadable;
    }

    private void deleteIndexed(String id) throws SQLException {
        try (var delete = db.prepareStatement("DELETE FROM history_fts WHERE session_id=?")) {
            delete.setString(1, id); delete.executeUpdate();
        }
        try (var delete = db.prepareStatement("DELETE FROM history_sources WHERE session_id=?")) {
            delete.setString(1, id); delete.executeUpdate();
        }
    }

    private void open() throws IOException, SQLException {
        if (closed) throw new IllegalStateException("History service is closed");
        if (db != null) return;
        Files.createDirectories(path.getParent());
        if (Files.isSymbolicLink(path)) throw new IOException("History index must not be a symlink");
        try {
            lockChannel = FileChannel.open(path.resolveSibling(path.getFileName() + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            try { lease = lockChannel.tryLock(); }
            catch (OverlappingFileLockException busy) { throw new IOException("History index is already in use", busy); }
            if (lease == null) throw new IOException("History index is already in use");
            db = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (var statement = db.createStatement()) {
                int owner = pragma("application_id"), version = pragma("user_version");
                boolean empty;
                try (var rows = statement.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' LIMIT 1")) { empty = !rows.next(); }
                if ((owner != APPLICATION_ID && !(owner == 0 && version == 0 && empty))
                        || (owner == APPLICATION_ID && version != SCHEMA_VERSION))
                    throw new SQLException("Refusing a foreign or incompatible database; use a dedicated derived index path");
                statement.execute("PRAGMA busy_timeout=1000");
                statement.execute("PRAGMA journal_mode=WAL");
                db.setAutoCommit(false);
                try {
                    statement.execute("CREATE TABLE IF NOT EXISTS history_state(source_key TEXT NOT NULL)");
                    statement.execute("CREATE TABLE IF NOT EXISTS history_sources(session_id TEXT PRIMARY KEY, revision TEXT NOT NULL, title TEXT NOT NULL)");
                    statement.execute("CREATE VIRTUAL TABLE IF NOT EXISTS history_fts USING fts5(session_id UNINDEXED,seq UNINDEXED,type UNINDEXED,time UNINDEXED,content UNINDEXED,search_text,tokenize='unicode61')");
                    String prior = null;
                    try (var rows = statement.executeQuery("SELECT source_key FROM history_state LIMIT 1")) { if (rows.next()) prior = rows.getString(1); }
                    if (!sourceKey.equals(prior)) {
                        statement.executeUpdate("DELETE FROM history_fts"); statement.executeUpdate("DELETE FROM history_sources");
                        statement.executeUpdate("DELETE FROM history_state");
                        try (var insert = db.prepareStatement("INSERT INTO history_state(source_key) VALUES(?)")) {
                            insert.setString(1, sourceKey); insert.executeUpdate();
                        }
                    }
                    statement.execute("PRAGMA application_id=" + APPLICATION_ID);
                    statement.execute("PRAGMA user_version=" + SCHEMA_VERSION);
                    db.commit();
                } catch (SQLException failure) { db.rollback(); throw failure; }
                finally { db.setAutoCommit(true); }
            }
        } catch (IOException | SQLException | RuntimeException failure) {
            release();
            throw failure;
        }
    }

    private int pragma(String name) throws SQLException {
        try (var statement = db.createStatement(); var rows = statement.executeQuery("PRAGMA " + name)) {
            if (!rows.next()) throw new SQLException("Missing index pragma");
            return rows.getInt(1);
        }
    }
    private void installCancellation(CancellationToken cancellation) throws SQLException {
        ProgressHandler.setHandler(db, 1000, new ProgressHandler() {
            protected int progress() { return cancellation.isCancelled() || Thread.currentThread().isInterrupted() ? 1 : 0; }
        });
    }
    private void clearCancellation() {
        if (db != null) try { ProgressHandler.clearHandler(db); }
        catch (SQLException failure) { LOG.log(System.Logger.Level.WARNING, "Cannot clear search progress callback", failure); }
    }
    private static void requireId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) throw new IllegalArgumentException("Invalid session id");
    }
    private void release() {
        if (db != null) try { db.close(); } catch (SQLException failure) { LOG.log(System.Logger.Level.WARNING, "Cannot close history index", failure); }
        db = null;
        if (lockChannel != null) try { lockChannel.close(); } catch (IOException failure) { LOG.log(System.Logger.Level.WARNING, "Cannot release history index lock", failure); }
        lockChannel = null; lease = null;
    }
    @Override public synchronized void close() { if (closed) return; closed = true; release(); }
}
