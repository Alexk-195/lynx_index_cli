// @file_purpose Schema migration v6 to v7 (SQLite user_version 6 -> 7); idempotent
// @keywords migration schema v6 v7 source_revision projects git
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV6toV7 implements SchemaMigration {

    @Override
    public int fromVersion() { return 6; }

    /**
     * v6 → v7: add nullable source_revision TEXT column to projects.
     * Records the git HEAD SHA (+ optional "-dirty" suffix) captured at index time.
     * NULL for non-git sources or when git is unavailable.
     * Idempotent: guards ALTER on column absence to avoid "duplicate column" on an
     * already-migrated DB.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (SchemaSql.columnExists(conn, "projects", "source_revision")) return;
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE projects ADD COLUMN source_revision TEXT");
        }
    }
}
