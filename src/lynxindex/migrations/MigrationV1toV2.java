// @file_purpose Schema migration v1 to v2 (SQLite user_version 1 -> 2); idempotent
// @keywords migration schema v1 v2 summary nodes v_nodes view
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV1toV2 implements SchemaMigration {

    @Override
    public int fromVersion() { return 1; }

    /** v1 → v2: add nullable summary column to nodes; recreate v_nodes view to include it. */
    @Override
    public void migrate(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE nodes ADD COLUMN summary TEXT");
            stmt.execute("DROP VIEW IF EXISTS v_nodes");
            stmt.execute(
                "CREATE VIEW v_nodes AS"
                + " SELECT n.id, p.name AS project, n.parent_id, t.name AS type, s.name AS state,"
                + "        n.path, n.hash, n.size_bytes, n.mtime, n.summary"
                + " FROM nodes n"
                + " JOIN projects     p ON p.id = n.project_id"
                + " JOIN node_types   t ON t.id = n.type_id"
                + " JOIN index_states s ON s.id = n.state_id"
            );
        }
    }
}
