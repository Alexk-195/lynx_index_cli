// @file_purpose Schema migration v3 to v4 (SQLite user_version 3 -> 4); idempotent
// @keywords migration schema v3 v4 keyword_nodes keywords_fts vocabulary
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV3toV4 implements SchemaMigration {

    @Override
    public int fromVersion() { return 3; }

    /**
     * v3 → v4: add keyword_nodes table and keywords_fts virtual table for vocabulary.
     * Idempotent: guards CREATE on table absence so re-running on an already-migrated DB is safe.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        if (!SchemaSql.tableExists(conn, "keyword_nodes")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(
                    "CREATE TABLE keyword_nodes ("
                    + "  token   TEXT    NOT NULL,"
                    + "  node_id INTEGER NOT NULL REFERENCES nodes(id),"
                    + "  PRIMARY KEY (token, node_id)"
                    + ")");
                stmt.execute("CREATE INDEX idx_kw_node ON keyword_nodes(node_id)");
            }
        }
        if (!SchemaSql.tableExists(conn, "keywords_fts")) {
            try (Statement stmt = conn.createStatement()) {
                stmt.execute(
                    "CREATE VIRTUAL TABLE keywords_fts USING fts5("
                    + "  token,"
                    + "  tokenize = 'trigram'"
                    + ")");
            }
        }
    }
}
