// @file_purpose Schema migration v5 to v6 (SQLite user_version 5 -> 6); idempotent
// @keywords migration schema v5 v6 relations table
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV5toV6 implements SchemaMigration {

    @Override
    public int fromVersion() { return 5; }

    /**
     * v5 → v6: add the relations table (general typed/directed edges, manual + future
     * extracted origins; targets stored by path and resolved lazily — see schema.sql).
     * Idempotent: guards CREATE on table absence so re-running on an already-migrated DB is safe.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (SchemaSql.tableExists(conn, "relations")) return;
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(
                "CREATE TABLE relations ("
                + "  id         INTEGER PRIMARY KEY,"
                + "  project_id INTEGER NOT NULL REFERENCES projects(id),"
                + "  src_path   TEXT    NOT NULL,"
                + "  dst_path   TEXT    NOT NULL,"
                + "  kind       TEXT    NOT NULL,"
                + "  origin     TEXT    NOT NULL,"
                + "  created_at INTEGER NOT NULL"
                + ")");
            stmt.execute("CREATE INDEX idx_relations_src ON relations(src_path)");
            stmt.execute("CREATE INDEX idx_relations_dst ON relations(dst_path)");
            stmt.execute("CREATE UNIQUE INDEX idx_relations_unique ON relations(project_id, src_path, dst_path, kind)");
        }
    }
}
