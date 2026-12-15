// @file_purpose Status section: database path, schema version, sources and (opt-in) node types / index states (ex db_info)
// @keywords status database schema version node types index states sqlite
package lynxindex.status;

import lynxindex.Database;
import lynxindex.DatabaseSchema;
import lynxindex.Projects;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** Collects database facts. Cheap by default; the grouped counts are only read when details are requested. */
public final class StatusDatabaseSection {

    /** A (label, count) pair, e.g. a node type and how many nodes have it. */
    public record Count(String label, long count) {}

    /** Result of {@link #collect}; {@code error} is non-null when the basic facts could not be read. */
    public record Result(String path, int schemaVersion, int expectedSchemaVersion,
                         List<Projects.SourceSummary> sources, String error,
                         String sqliteVersion, boolean fts5,
                         List<Count> nodeTypes, List<Count> indexStates,
                         int totalSources) {
        public boolean schemaMatches() { return schemaVersion == expectedSchemaVersion; }
    }

    private StatusDatabaseSection() {}

    /** @param sourceFilter null for all sources, else the set of source names to keep */
    public static Result collect(Connection conn, boolean details, java.util.Set<String> sourceFilter) {
        int version = -1;
        List<Projects.SourceSummary> sources = new ArrayList<>();
        String error = null;
        int total = 0;
        try {
            version = readUserVersion(conn);
            for (Projects.SourceSummary s : new Projects(conn).listAllWithCounts()) {
                total++;
                if (sourceFilter == null || sourceFilter.contains(s.name())) sources.add(s);
            }
        } catch (SQLException e) {
            error = e.getMessage();
        }
        String sqliteVersion = null;
        boolean fts5 = false;
        List<Count> nodeTypes = List.of(), states = List.of();
        if (details && error == null) {
            try {
                sqliteVersion = Database.getSqliteVersion(conn);
                fts5 = Database.hasFts5(conn);
                nodeTypes = counts(conn,
                    "SELECT t.name, COUNT(n.id) FROM node_types t LEFT JOIN nodes n ON n.type_id = t.id "
                    + "GROUP BY t.id, t.name ORDER BY t.name");
                states = counts(conn,
                    "SELECT s.name, COUNT(n.id) FROM index_states s LEFT JOIN nodes n ON n.state_id = s.id "
                    + "GROUP BY s.id, s.name ORDER BY s.name");
            } catch (SQLException e) {
                error = e.getMessage();
            }
        }
        return new Result(Database.getPath(), version, DatabaseSchema.SCHEMA_VERSION, sources, error,
            sqliteVersion, fts5, nodeTypes, states, total);
    }

    /** Reads the SQLite {@code PRAGMA user_version} (the stamped schema version). */
    public static int readUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static List<Count> counts(Connection conn, String sql) throws SQLException {
        List<Count> out = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) out.add(new Count(rs.getString(1), rs.getLong(2)));
        }
        return out;
    }
}
