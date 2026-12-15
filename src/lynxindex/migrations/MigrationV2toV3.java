// @file_purpose Schema migration v2 to v3 (SQLite user_version 2 -> 3); idempotent
// @keywords migration schema v2 v3 root_node_id projects
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV2toV3 implements SchemaMigration {

    @Override
    public int fromVersion() { return 2; }

    /**
     * v2 → v3: add root_node_id to projects (nullable FK to nodes.id).
     * Idempotent: fresh DBs already have the column from the base schema, while
     * older upgraded DBs (created before it was added to schema.sql, with no
     * back-fill migration) do not — so guard the ALTER on the column's absence
     * to avoid a "duplicate column" failure on the former.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (SchemaSql.columnExists(conn, "projects", "root_node_id")) return;
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE projects ADD COLUMN root_node_id INTEGER REFERENCES nodes(id)");
        }
    }
}
