// @file_purpose Schema migration v16 to v17 (SQLite user_version 16 -> 17): nullable nodes.skip_reason for files skipped on index/refresh (ticket 2720); idempotent
// @keywords MigrationV16toV17 migration v16 v17 nodes skip_reason skipped binary too_large columnExists idempotent
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV16toV17 implements SchemaMigration {

    @Override
    public int fromVersion() { return 16; }

    /**
     * v16 → v17: nullable {@code nodes.skip_reason} (BINARY or TOO_LARGE) for a file node that is kept
     * for name search but has no chunks (state {@code skipped}). Idempotent. The DDL must stay
     * identical to {@code src/sql/schema.sql}.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.columnExists(conn, "nodes", "skip_reason")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE nodes ADD COLUMN skip_reason TEXT");
            }
        }
    }
}
