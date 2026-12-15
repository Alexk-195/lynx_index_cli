// @file_purpose Schema migration v15 to v16 (SQLite user_version 15 -> 16): source_config key/value table for per-source settings (ticket 2381); idempotent
// @keywords MigrationV15toV16 migration v15 v16 source_config project_id tableExists user_version idempotent h_language
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV15toV16 implements SchemaMigration {

    @Override
    public int fromVersion() { return 15; }

    /**
     * v15 → v16: adds {@code source_config}, a generic per-source key/value table (first key:
     * {@code h_language}). Pure addition, guarded by {@link SchemaSql#tableExists}, so re-running is a
     * no-op. The DDL must stay identical to {@code src/sql/schema.sql}.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (SchemaSql.tableExists(conn, "source_config")) return;
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE source_config ("
                + " project_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,"
                + " key TEXT NOT NULL,"
                + " value TEXT NOT NULL,"
                + " PRIMARY KEY (project_id, key))");
        }
    }
}
