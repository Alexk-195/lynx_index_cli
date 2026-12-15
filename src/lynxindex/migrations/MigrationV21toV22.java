// @file_purpose Schema migration v21 to v22 (SQLite user_version 21 -> 22): drops the unused relations table and its three indexes (ticket 2920); logs a WARNING with the row count and kinds when rows existed; idempotent
// @keywords MigrationV21toV22 migration v21 v22 relations drop table idx_relations_src idx_relations_dst idx_relations_unique warning row count idempotent
package lynxindex.migrations;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * v21 → v22: the {@code relations} table (manually asserted edges between node paths, ticket 1410) is dropped together
 * with {@code idx_relations_src}, {@code idx_relations_dst} and {@code idx_relations_unique}; the add_relation,
 * remove_relation and list_relations commands are gone (ticket 2920) and nothing else read the table. The removal is
 * the owner's decision, so rows are dropped too, but never silently: when the table held rows a WARNING with the row
 * count and the count per kind is logged. Idempotent ({@code DROP ... IF EXISTS}; a database without the table logs
 * nothing). Dropping the table drops its indexes with it; the explicit drops only make the intent visible.
 */
final class MigrationV21toV22 implements SchemaMigration {

    private static final Logger LOG = Logger.getLogger(MigrationV21toV22.class.getName());

    @Override
    public int fromVersion() { return 21; }

    @Override
    public void migrate(Connection conn) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            if (tableExists(stmt)) {
                warnAboutRows(stmt);
            }
            stmt.execute("DROP INDEX IF EXISTS idx_relations_src");
            stmt.execute("DROP INDEX IF EXISTS idx_relations_dst");
            stmt.execute("DROP INDEX IF EXISTS idx_relations_unique");
            stmt.execute("DROP TABLE IF EXISTS relations");
        }
    }

    private static boolean tableExists(Statement stmt) throws SQLException {
        try (ResultSet rs = stmt.executeQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'relations'")) {
            return rs.next();
        }
    }

    private static void warnAboutRows(Statement stmt) throws SQLException {
        long total = 0;
        StringBuilder kinds = new StringBuilder();
        try (ResultSet rs = stmt.executeQuery("SELECT kind, COUNT(*) FROM relations GROUP BY kind ORDER BY kind")) {
            while (rs.next()) {
                total += rs.getLong(2);
                if (kinds.length() > 0) kinds.append(", ");
                kinds.append(rs.getString(1)).append('=').append(rs.getLong(2));
            }
        }
        if (total > 0) {
            LOG.log(Level.WARNING, "Migration v22 drops the removed relations table with " + total + " row(s); kinds: " + kinds);
        }
    }
}
