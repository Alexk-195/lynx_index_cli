// @file_purpose Schema migration v10 to v11 (SQLite user_version 10 -> 11); idempotent
// @keywords migration schema v10 v11 update_type auto_refresh git
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV10toV11 implements SchemaMigration {

    @Override
    public int fromVersion() { return 10; }

    /** v10 → v11: nullable auto_refresh.update_type ('git' = pull before refresh). Idempotent. */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.columnExists(conn, "auto_refresh", "update_type")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE auto_refresh ADD COLUMN update_type TEXT");
            }
        }
    }
}
