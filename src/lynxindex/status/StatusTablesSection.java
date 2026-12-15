// @file_purpose Status section: application tables with row counts, capped by default and exact on request (ex db_stats)
// @keywords status tables row counts capped exact COUNT shadow fts5 fast huge
package lynxindex.status;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Row counts per application table. A plain COUNT(*) walks the whole table, which is slow on
 * multi-GB databases, so by default each count is capped at {@link #CAP}: the query counts at
 * most CAP+1 rows and larger tables are reported as "&gt;CAP". {@code exact} does real COUNT(*).
 */
public final class StatusTablesSection {

    /** Default cap for fast counting. */
    public static final long CAP = 100_000;

    /** One table; {@code capped} means the real count is greater than {@code count}. */
    public record TableCount(String name, long count, boolean capped, String error) {
        public String display() {
            if (error != null) return "error";
            return capped ? ">" + count : String.valueOf(count);
        }
    }

    public record Result(List<TableCount> tables, long total, boolean totalIsLowerBound) {}

    private StatusTablesSection() {}

    public static Result collect(Connection conn, boolean exact) throws SQLException {
        List<TableCount> out = new ArrayList<>();
        long total = 0;
        boolean lowerBound = false;
        for (String table : discoverAppTables(conn)) {
            TableCount tc = count(conn, table, exact);
            out.add(tc);
            if (tc.error() == null) {
                total += tc.count();
                if (tc.capped()) lowerBound = true;
            }
        }
        return new Result(out, total, lowerBound);
    }

    static TableCount count(Connection conn, String table, boolean exact) {
        String quoted = "\"" + table.replace("\"", "\"\"") + "\"";
        String sql = exact
            ? "SELECT COUNT(*) FROM " + quoted
            : "SELECT COUNT(*) FROM (SELECT 1 FROM " + quoted + " LIMIT " + (CAP + 1) + ")";
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            long n = rs.next() ? rs.getLong(1) : 0;
            if (!exact && n > CAP) return new TableCount(table, CAP, true, null);
            return new TableCount(table, n, false, null);
        } catch (SQLException e) {
            return new TableCount(table, 0, false, e.getMessage());
        }
    }

    /** Application tables, excluding sqlite_* and the shadow tables of virtual (FTS5) tables. */
    static List<String> discoverAppTables(Connection conn) throws SQLException {
        Set<String> shadowPrefixes = new HashSet<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT name FROM sqlite_master WHERE type='table' AND sql LIKE 'CREATE VIRTUAL TABLE%'")) {
            while (rs.next()) shadowPrefixes.add(rs.getString(1) + "_");
        }
        List<String> tables = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
            while (rs.next()) {
                String name = rs.getString(1);
                boolean shadow = false;
                for (String p : shadowPrefixes) if (name.startsWith(p)) { shadow = true; break; }
                if (!shadow) tables.add(name);
            }
        }
        return tables;
    }
}
