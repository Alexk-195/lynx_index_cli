// @file_purpose Schema migration v13 to v14 (SQLite user_version 13 -> 14): auto_refresh table rebuild for cron schedules (ticket 2272); idempotent
// @keywords migration schema v13 v14 auto_refresh cron next_run_at interval_s nullable table rebuild transaction backfill
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV13toV14 implements SchemaMigration {

    @Override
    public int fromVersion() { return 13; }

    /**
     * v13 → v14: {@code auto_refresh.interval_s} becomes nullable and the table gains {@code cron}
     * and {@code next_run_at}. SQLite cannot drop {@code NOT NULL} with {@code ALTER}, so the table
     * is rebuilt (create new, copy, drop, rename, re-index) inside one transaction.
     * {@code next_run_at} is backfilled as {@code coalesce(last_run_at, 0) + interval_s}, which
     * keeps every existing row's due-ness. Idempotent: skipped once {@code cron} exists.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (SchemaSql.columnExists(conn, "auto_refresh", "cron")) return;
        boolean outerAutoCommit = conn.getAutoCommit();
        if (outerAutoCommit) conn.setAutoCommit(false);
        try (Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS auto_refresh_new");
            st.execute("CREATE TABLE auto_refresh_new ("
                + " id INTEGER PRIMARY KEY,"
                + " source_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,"
                + " folder TEXT,"
                + " interval_s INTEGER,"
                + " cron TEXT,"
                + " next_run_at INTEGER,"
                + " enabled INTEGER NOT NULL DEFAULT 1,"
                + " last_run_at INTEGER,"
                + " last_status TEXT,"
                + " progress TEXT,"
                + " progress_at INTEGER,"
                + " update_type TEXT,"
                + " last_revision TEXT,"
                + " CHECK ((interval_s IS NULL) <> (cron IS NULL)))");
            st.execute("INSERT INTO auto_refresh_new (id, source_id, folder, interval_s, cron, next_run_at, enabled,"
                + " last_run_at, last_status, progress, progress_at, update_type, last_revision)"
                + " SELECT id, source_id, folder, interval_s, NULL, coalesce(last_run_at, 0) + interval_s, enabled,"
                + " last_run_at, last_status, progress, progress_at, update_type, last_revision FROM auto_refresh");
            st.execute("DROP TABLE auto_refresh");
            st.execute("ALTER TABLE auto_refresh_new RENAME TO auto_refresh");
            st.execute("CREATE INDEX IF NOT EXISTS idx_auto_refresh_source ON auto_refresh(source_id)");
            if (outerAutoCommit) conn.commit();
        } catch (SQLException | RuntimeException e) {
            if (outerAutoCommit) conn.rollback();
            throw e;
        } finally {
            if (outerAutoCommit) conn.setAutoCommit(true);
        }
    }
}
