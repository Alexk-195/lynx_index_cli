// @file_purpose Schema migration v11 to v12 (SQLite user_version 11 -> 12); idempotent
// @keywords migration schema v11 v12 last_revision auto_refresh
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV11toV12 implements SchemaMigration {

    @Override
    public int fromVersion() { return 11; }

    /** v11 → v12: nullable auto_refresh.last_revision (per-row git HEAD of the last successful refresh). Idempotent. */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.columnExists(conn, "auto_refresh", "last_revision")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE auto_refresh ADD COLUMN last_revision TEXT");
            }
        }
    }
}
