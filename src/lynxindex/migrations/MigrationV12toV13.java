// @file_purpose Schema migration v12 to v13 (SQLite user_version 12 -> 13); idempotent
// @keywords migration schema v12 v13 projects description source
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV12toV13 implements SchemaMigration {

    @Override
    public int fromVersion() { return 12; }

    /** v12 → v13: nullable projects.description (free-text source description). Idempotent. */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.columnExists(conn, "projects", "description")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE projects ADD COLUMN description TEXT");
            }
        }
    }
}
