// @file_purpose Schema migration v4 to v5 (SQLite user_version 4 -> 5); idempotent
// @keywords migration schema v4 v5 version nodes v_nodes view
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV4toV5 implements SchemaMigration {

    @Override
    public int fromVersion() { return 4; }

    /**
     * v4 → v5: add nullable version TEXT column to nodes; recreate v_nodes view to include it.
     * Idempotent: guards ALTER on column absence to avoid "duplicate column" on an
     * already-migrated DB.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.columnExists(conn, "nodes", "version")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE nodes ADD COLUMN version TEXT");
            }
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DROP VIEW IF EXISTS v_nodes");
            stmt.execute(
                "CREATE VIEW v_nodes AS"
                + " SELECT n.id, p.name AS project, n.parent_id, t.name AS type, s.name AS state,"
                + "        n.path, n.hash, n.size_bytes, n.mtime, n.summary, n.version"
                + " FROM nodes n"
                + " JOIN projects     p ON p.id = n.project_id"
                + " JOIN node_types   t ON t.id = n.type_id"
                + " JOIN index_states s ON s.id = n.state_id"
            );
        }
    }
}
