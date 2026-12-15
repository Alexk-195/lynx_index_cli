// @file_purpose Schema migration v9 to v10 (SQLite user_version 9 -> 10); idempotent
// @keywords migration schema v9 v10 drop keyword vocabulary confirm interactive
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

final class MigrationV9toV10 implements SchemaMigration {

    @Override
    public int fromVersion() { return 9; }

    /**
     * v9 → v10: drop the keyword vocabulary (keyword_nodes, idx_kw_node, keywords_fts) — it had
     * no MCP consumer and dominated index size and refresh time. Idempotent. Asks first on an
     * interactive terminal. Space is not returned to the OS until a VACUUM.
     */
    @Override
    public void migrate(Connection conn) throws SQLException {
        boolean hasVocabulary = SchemaSql.tableExists(conn, "keyword_nodes") || SchemaSql.tableExists(conn, "keywords_fts");
        if (hasVocabulary && !confirmVocabularyDrop(conn)) {
            throw new SQLException("Schema migration v9 → v10 (drop the unused keyword vocabulary) was "
                + "declined. This version cannot open the database without it; re-run and answer 'y'.");
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("DROP INDEX IF EXISTS idx_kw_node");
            stmt.execute("DROP TABLE IF EXISTS keyword_nodes");
            stmt.execute("DROP TABLE IF EXISTS keywords_fts");
        }
    }

    /**
     * Asks the user before the irreversible vocabulary drop. Only an interactive terminal is
     * asked; headless runs (MCP server, scripts, tests) have no one to answer and migrate
     * directly — the dropped data is derived and was never served over MCP.
     */
    private static boolean confirmVocabularyDrop(Connection conn) {
        if (!lynxindex.Interactive.isTerminal()) return true;
        java.io.Console console = System.console();
        long rows = -1;
        try (Statement st = conn.createStatement();
             java.sql.ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM keyword_nodes")) {
            if (rs.next()) rows = rs.getLong(1);
        } catch (SQLException ignored) { /* count is informational only */ }
        String answer;
        try {
            answer = console.readLine("Database schema v9 → v10: drop the unused keyword vocabulary "
            + "(keyword_nodes%s, keywords_fts)? This cannot be undone and may take a while on a large "
            + "DB; run VACUUM afterwards to reclaim disk space. Migrate now? [y/N] ",
            rows >= 0 ? " — " + rows + " rows" : "");
        } catch (java.io.IOError e) {
            // Terminal vanished mid-prompt (closed stdin): no answer means no (ticket 2770).
            System.err.println("Schema migration v9 → v10 not confirmed (input closed: " + e.getCause()
                + "). Re-run from an interactive terminal and answer 'y', or run headless (stdin not a terminal) to migrate without a prompt.");
            return false;
        }
        return answer != null && answer.trim().toLowerCase().startsWith("y");
    }
}
