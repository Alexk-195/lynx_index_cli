// @file_purpose Schema migration v18 to v19 (SQLite user_version 18 -> 19): table reports for stored report SQL (ticket 2820); idempotent
// @keywords MigrationV18toV19 migration v18 v19 reports table name description sql params created tableExists idempotent
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV18toV19 implements SchemaMigration {

    @Override
    public int fromVersion() { return 18; }

    /**
     * v18 → v19: table {@code reports} (named SELECT over the report views, stored with description and declared
     * parameters). Idempotent. The DDL must stay identical to {@code src/sql/schema.sql}.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (SchemaSql.tableExists(conn, "reports")) return;
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("""
CREATE TABLE reports (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  name        TEXT NOT NULL UNIQUE,
  description TEXT NOT NULL,
  sql         TEXT NOT NULL,
  params      TEXT NOT NULL DEFAULT '',
  created     INTEGER NOT NULL
)""");
        }
    }
}
