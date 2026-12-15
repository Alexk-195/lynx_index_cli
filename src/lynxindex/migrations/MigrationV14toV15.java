// @file_purpose Schema migration v14 to v15 (SQLite user_version 14 -> 15): parsers, parsed_files, elements tables for Tree-sitter structural indexing (ticket 2370); idempotent
// @keywords MigrationV14toV15 migration v14 v15 parsers parsed_files elements tableExists qualified_name doc_text idx_elements_qname tree-sitter
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV14toV15 implements SchemaMigration {

    @Override
    public int fromVersion() { return 14; }

    /**
     * v14 → v15: adds {@code parsers}, {@code parsed_files} and {@code elements} (storage only; parsing
     * is a separate ticket). Pure additions, so no table rebuild. Each object is guarded by
     * {@link SchemaSql#tableExists} / {@code IF NOT EXISTS}, so re-running is a no-op. The DDL must
     * stay identical to {@code src/sql/schema.sql}.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            if (!SchemaSql.tableExists(conn, "parsers")) {
                st.execute("CREATE TABLE parsers ("
                    + " id INTEGER PRIMARY KEY,"
                    + " name TEXT NOT NULL UNIQUE)");
            }
            if (!SchemaSql.tableExists(conn, "parsed_files")) {
                st.execute("CREATE TABLE parsed_files ("
                    + " file_id INTEGER PRIMARY KEY REFERENCES nodes(id) ON DELETE CASCADE,"
                    + " parser_id INTEGER NOT NULL REFERENCES parsers(id),"
                    + " error TEXT)");
            }
            if (!SchemaSql.tableExists(conn, "elements")) {
                st.execute("CREATE TABLE elements ("
                    + " id INTEGER PRIMARY KEY,"
                    + " file_id INTEGER NOT NULL REFERENCES nodes(id) ON DELETE CASCADE,"
                    + " parent_id INTEGER REFERENCES elements(id) ON DELETE CASCADE,"
                    + " kind TEXT NOT NULL,"
                    + " qualified_name TEXT NOT NULL,"
                    + " return_type TEXT,"
                    + " start_line INTEGER NOT NULL,"
                    + " end_line INTEGER NOT NULL,"
                    + " doc_text TEXT,"
                    + " doc_start_line INTEGER,"
                    + " doc_end_line INTEGER,"
                    + " UNIQUE (file_id, kind, qualified_name, start_line))");
            }
            st.execute("CREATE INDEX IF NOT EXISTS idx_elements_parent ON elements(parent_id)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_elements_qname ON elements(qualified_name)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_elements_kind ON elements(kind)");
        }
    }
}
