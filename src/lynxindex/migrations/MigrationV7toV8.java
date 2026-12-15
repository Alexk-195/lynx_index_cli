// @file_purpose Schema migration v7 to v8 (SQLite user_version 7 -> 8); idempotent
// @keywords migration schema v7 v8 auto_refresh table idx_nodes_project_path
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV7toV8 implements SchemaMigration {

    @Override
    public int fromVersion() { return 7; }

    /**
     * v7 → v8: add the auto_refresh table (background refresh schedule; see DESIGN.md / #1590)
     * and a composite (project_id, path) index on nodes that a prefix range scan needs (see
     * {@link lynxindex.Nodes#listFilesByProjectUnderPrefix}, #1592) — without it, SQLite's planner
     * prefers the plain project_id index over the path UNIQUE index for that query shape and
     * ends up scanning every node in the project. Idempotent: guards each CREATE on its
     * absence so re-running on an already-migrated DB is safe.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.tableExists(conn, "auto_refresh")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(
                    "CREATE TABLE auto_refresh ("
                    + "  id          INTEGER PRIMARY KEY,"
                    + "  source_id   INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,"
                    + "  folder      TEXT,"
                    + "  interval_s  INTEGER NOT NULL,"
                    + "  enabled     INTEGER NOT NULL DEFAULT 1,"
                    + "  last_run_at INTEGER,"
                    + "  last_status TEXT"
                    + ")");
                stmt.execute("CREATE INDEX idx_auto_refresh_source ON auto_refresh(source_id)");
            }
        }
        if (!SchemaSql.indexExists(conn, "idx_nodes_project_path")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("CREATE INDEX idx_nodes_project_path ON nodes(project_id, path)");
            }
        }
    }
}
