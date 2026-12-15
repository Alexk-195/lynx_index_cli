// @file_purpose Schema migration v20 to v21 (SQLite user_version 20 -> 21): nodes and chunks rebuilt with INTEGER PRIMARY KEY AUTOINCREMENT so row ids are never reused (ticket 2881); one transaction, idempotent
// @keywords MigrationV20toV21 migration v20 v21 AUTOINCREMENT sqlite_sequence nodes chunks table rebuild foreign_keys foreign_key_check views nodes_fts idempotent
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * v20 → v21: {@code nodes.id} and {@code chunks.id} become {@code INTEGER PRIMARY KEY AUTOINCREMENT}. Without it
 * SQLite gives a new row {@code max(id)+1}, so the id of a deleted highest row comes back for a different file or
 * chunk (the chunk id is also the Meilisearch document id). SQLite cannot add AUTOINCREMENT in place, so each table
 * is rebuilt (create {@code <t>_new}, copy all rows with their ids, drop, rename, recreate indexes) in ONE
 * transaction with {@code PRAGMA foreign_keys = OFF} (the pragma is a no-op inside a transaction, so it is set
 * before and restored after). The copy seeds {@code sqlite_sequence} with {@code max(id)}; ids freed before this
 * migration cannot be known and may still be handed out once more. {@code nodes_fts} is keyed by the node id and
 * ids do not change, so it stays valid. The four views are dropped and recreated. {@code elements} is left alone
 * on purpose (its ids are not stable across reparses anyway and no id of it is handed out). The DDL must stay
 * identical to {@code src/sql/schema.sql}. Idempotent: guarded by the stored CREATE TABLE text.
 */
final class MigrationV20toV21 implements SchemaMigration {

    @Override
    public int fromVersion() { return 20; }

    @Override
    public void migrate(Connection conn) throws SQLException {
        boolean nodesDone = isAutoincrement(conn, "nodes");
        boolean chunksDone = isAutoincrement(conn, "chunks");
        if (nodesDone && chunksDone) return;

        boolean oldAuto = conn.getAutoCommit();
        boolean fkWasOn;
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery("PRAGMA foreign_keys")) {
            fkWasOn = rs.next() && rs.getInt(1) == 1;
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA foreign_keys = OFF");
        }
        try {
            conn.setAutoCommit(false);
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("DROP VIEW IF EXISTS v_nodes");
                stmt.execute("DROP VIEW IF EXISTS v_chunks");
                stmt.execute("DROP VIEW IF EXISTS v_files");
                stmt.execute("DROP VIEW IF EXISTS v_elements");
                if (!nodesDone) rebuildNodes(stmt);
                if (!chunksDone) rebuildChunks(stmt);
                seedSequence(stmt, "nodes");
                seedSequence(stmt, "chunks");
                stmt.execute(V_NODES);
                stmt.execute(V_CHUNKS);
                stmt.execute(MigrationV17toV18.V_FILES);
                stmt.execute(MigrationV17toV18.V_ELEMENTS);
                try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_key_check")) {
                    if (rs.next()) {
                        throw new SQLException("Migration v21: foreign key violation in table " + rs.getString(1)
                            + " (rowid " + rs.getLong(2) + " references " + rs.getString(3) + "); rolled back.");
                    }
                }
            }
            conn.commit();
        } catch (SQLException | RuntimeException e) {
            try { conn.rollback(); } catch (SQLException ignored) {}
            throw e;
        } finally {
            conn.setAutoCommit(oldAuto);
            if (fkWasOn) {
                try (Statement stmt = conn.createStatement()) { stmt.execute("PRAGMA foreign_keys = ON"); }
            }
        }
    }

    /** True when the stored CREATE TABLE text of {@code table} contains AUTOINCREMENT. */
    private static boolean isAutoincrement(Connection conn, String table) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = '" + table + "'")) {
            return rs.next() && rs.getString(1) != null && rs.getString(1).toUpperCase().contains("AUTOINCREMENT");
        }
    }

    private static void rebuildNodes(Statement stmt) throws SQLException {
        stmt.execute(NODES_DDL.replace("CREATE TABLE nodes (", "CREATE TABLE nodes_new ("));
        stmt.execute("INSERT INTO nodes_new (id, project_id, parent_id, type_id, state_id, path, hash, size_bytes, mtime,"
            + " summary, version, skip_reason) SELECT id, project_id, parent_id, type_id, state_id, path, hash, size_bytes,"
            + " mtime, summary, version, skip_reason FROM nodes");
        stmt.execute("DROP TABLE nodes");
        stmt.execute("ALTER TABLE nodes_new RENAME TO nodes");
        stmt.execute("CREATE INDEX idx_nodes_project ON nodes(project_id)");
        stmt.execute("CREATE INDEX idx_nodes_parent  ON nodes(parent_id)");
        stmt.execute("CREATE INDEX idx_nodes_state   ON nodes(state_id)");
        stmt.execute("CREATE INDEX idx_nodes_project_path ON nodes(project_id, path)");
    }

    private static void rebuildChunks(Statement stmt) throws SQLException {
        stmt.execute(CHUNKS_DDL.replace("CREATE TABLE chunks (", "CREATE TABLE chunks_new ("));
        stmt.execute("INSERT INTO chunks_new (id, file_id, start_byte, end_byte, start_line, end_line, partial)"
            + " SELECT id, file_id, start_byte, end_byte, start_line, end_line, partial FROM chunks");
        stmt.execute("DROP TABLE chunks");
        stmt.execute("ALTER TABLE chunks_new RENAME TO chunks");
        stmt.execute("CREATE INDEX idx_chunks_file ON chunks(file_id)");
    }

    /** The copy already leaves max(id) in sqlite_sequence; make sure of it (an empty table gets no row, which means 0). */
    private static void seedSequence(Statement stmt, String table) throws SQLException {
        long max;
        try (ResultSet rs = stmt.executeQuery("SELECT coalesce(max(id), 0) FROM " + table)) {
            max = rs.next() ? rs.getLong(1) : 0;
        }
        long seq = -1;
        try (ResultSet rs = stmt.executeQuery("SELECT seq FROM sqlite_sequence WHERE name = '" + table + "'")) {
            if (rs.next()) seq = rs.getLong(1);
        }
        if (seq < 0 && max > 0) {
            stmt.execute("INSERT INTO sqlite_sequence (name, seq) VALUES ('" + table + "', " + max + ")");
        } else if (seq >= 0 && seq < max) {
            stmt.execute("UPDATE sqlite_sequence SET seq = " + max + " WHERE name = '" + table + "'");
        }
    }

    private static final String NODES_DDL = """
CREATE TABLE nodes (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  project_id INTEGER NOT NULL REFERENCES projects(id),
  parent_id  INTEGER REFERENCES nodes(id),
  type_id    INTEGER NOT NULL REFERENCES node_types(id),
  state_id   INTEGER NOT NULL REFERENCES index_states(id),
  path       TEXT NOT NULL UNIQUE,
  hash       INTEGER,
  size_bytes INTEGER,
  mtime      INTEGER,
  summary    TEXT,
  version    TEXT,
  skip_reason TEXT
)""";

    private static final String CHUNKS_DDL = """
CREATE TABLE chunks (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  file_id    INTEGER NOT NULL REFERENCES nodes(id),
  start_byte INTEGER NOT NULL,
  end_byte   INTEGER NOT NULL,
  start_line INTEGER NOT NULL,
  end_line   INTEGER NOT NULL,
  partial    INTEGER NOT NULL DEFAULT 0
)""";

    private static final String V_NODES = """
CREATE VIEW v_nodes AS
SELECT n.id, p.name AS project, n.parent_id, t.name AS type, s.name AS state,
       n.path, n.hash, n.size_bytes, n.mtime, n.summary, n.version
FROM nodes n
JOIN projects     p ON p.id = n.project_id
JOIN node_types   t ON t.id = n.type_id
JOIN index_states s ON s.id = n.state_id""";

    private static final String V_CHUNKS = """
CREATE VIEW v_chunks AS
SELECT c.id, n.path, c.start_byte, c.end_byte,
       c.start_line, c.end_line, c.partial
FROM chunks c
JOIN nodes n ON n.id = c.file_id
ORDER BY n.path, c.start_byte""";
}
