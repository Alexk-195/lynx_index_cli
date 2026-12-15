// @file_purpose Schema migration v22 to v23 (SQLite user_version 22 -> 23): grep_index_pending table, its project index and the three triggers on nodes that keep the grep index exact (ticket 3023); idempotent
// @keywords MigrationV22toV23 migration v22 v23 grep_index_pending grep_pending_ins grep_pending_upd grep_pending_del triggers nodes grep trigram index idempotent
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * v22 → v23: the table {@code grep_index_pending} and the triggers {@code grep_pending_ins}, {@code grep_pending_upd} and
 * {@code grep_pending_del} on {@code nodes} (ticket 3023). They list every file node whose entry in the grep trigram index may
 * be wrong, in the same transaction that changed the node. The statements are the same text as in {@code src/sql/schema.sql}, so
 * fresh and migrated databases have an identical schema. Existing rows are not added: a source without an index is scanned,
 * and its first index build starts from an empty pending set. Idempotent: each object is created only when it is missing.
 */
final class MigrationV22toV23 implements SchemaMigration {

    /** Keep in sync with src/sql/schema.sql. */
    static final String[][] OBJECTS = {
        {"table", "grep_index_pending",
            "CREATE TABLE grep_index_pending (node_id INTEGER PRIMARY KEY, project_id INTEGER NOT NULL)"},
        {"index", "idx_grep_pending_project",
            "CREATE INDEX idx_grep_pending_project ON grep_index_pending(project_id)"},
        {"trigger", "grep_pending_ins",
            "CREATE TRIGGER grep_pending_ins AFTER INSERT ON nodes WHEN NEW.type_id = 1 BEGIN INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (NEW.id, NEW.project_id); END"},
        {"trigger", "grep_pending_upd",
            "CREATE TRIGGER grep_pending_upd AFTER UPDATE OF hash, state_id, size_bytes, type_id ON nodes WHEN (NEW.type_id = 1 OR OLD.type_id = 1) AND (OLD.hash IS NOT NEW.hash OR OLD.state_id <> NEW.state_id OR OLD.size_bytes IS NOT NEW.size_bytes OR OLD.type_id <> NEW.type_id) BEGIN INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (NEW.id, NEW.project_id); END"},
        {"trigger", "grep_pending_del",
            "CREATE TRIGGER grep_pending_del AFTER DELETE ON nodes WHEN OLD.type_id = 1 BEGIN INSERT OR IGNORE INTO grep_index_pending(node_id, project_id) VALUES (OLD.id, OLD.project_id); END"},
    };

    @Override
    public int fromVersion() { return 22; }

    @Override
    public void migrate(Connection conn) throws SQLException {
        for (String[] o : OBJECTS) {
            if (SchemaSql.objectExists(conn, o[0], o[1])) continue;
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(o[2]);
            }
        }
    }
}
