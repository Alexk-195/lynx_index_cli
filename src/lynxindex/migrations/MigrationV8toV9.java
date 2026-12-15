// @file_purpose Schema migration v8 to v9 (SQLite user_version 8 -> 9); idempotent
// @keywords migration schema v8 v9 progress progress_at max_file_kb
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV8toV9 implements SchemaMigration {

    @Override
    public int fromVersion() { return 8; }

    /**
     * v8 → v9: add the live-progress columns to auto_refresh — {@code progress} (e.g.
     * "reconciling 42% (1234/2900 files)") and {@code progress_at} (epoch seconds of the last
     * update). Both are NULL while no background refresh of the row is running. Written by the
     * process running the scheduler, read by {@code auto_refresh_list}/{@code verify} in another.
     * Also adds projects.max_file_kb, the per-source --max_file_kb that refreshes omitting the
     * flag reuse. Idempotent: each ALTER is guarded on the column's absence.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            if (!SchemaSql.columnExists(conn, "auto_refresh", "progress")) {
                stmt.execute("ALTER TABLE auto_refresh ADD COLUMN progress TEXT");
            }
            if (!SchemaSql.columnExists(conn, "auto_refresh", "progress_at")) {
                stmt.execute("ALTER TABLE auto_refresh ADD COLUMN progress_at INTEGER");
            }
            if (!SchemaSql.columnExists(conn, "projects", "max_file_kb")) {
                stmt.execute("ALTER TABLE projects ADD COLUMN max_file_kb INTEGER");
            }
        }
    }
}
