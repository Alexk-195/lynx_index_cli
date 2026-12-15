// @file_purpose DAL for nodes_fts: FTS5 trigram table for filename/path substring search. See docs/schema.md.
// @keywords nodes_fts FileGlob-delegate glob-to-LIKE FTS5 trigram filename path rowid upsert deleteByProject deleteByPathPrefix
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class NodesFts {

    /** One name match; {@code skipReason} is BINARY or TOO_LARGE for a file kept by name only (ticket 2720), else null. */
    public record Entry(long nodeId, String filename, String path, String skipReason, Long sizeBytes, Long hash) {
        public Entry(long nodeId, String filename, String path) { this(nodeId, filename, path, null, null, null); }
    }

    private final Connection conn;

    public NodesFts(Connection conn) {
        this.conn = conn;
    }

    /**
     * Inserts or replaces a row in nodes_fts. rowid mirrors nodes.id.
     * Call within the same transaction as the nodes upsert.
     */
    public void upsert(long nodeId, String filename, String path) throws SQLException {
        delete(nodeId);
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO nodes_fts(rowid, filename, path) VALUES (?, ?, ?)")) {
            ps.setLong(1, nodeId);
            ps.setString(2, filename);
            ps.setString(3, path);
            ps.executeUpdate();
        }
    }

    /** Removes the nodes_fts row for the given nodeId (no-op if absent). */
    public void delete(long nodeId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM nodes_fts WHERE rowid = ?")) {
            ps.setLong(1, nodeId);
            ps.executeUpdate();
        }
    }

    /** Removes all nodes_fts rows belonging to nodes of the given project. */
    public void deleteByProject(long projectId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM nodes_fts WHERE rowid IN ("
                + "SELECT id FROM nodes WHERE project_id = ?)")) {
            ps.setLong(1, projectId);
            ps.executeUpdate();
        }
    }

    /** Removes all nodes_fts rows whose path starts with the given project prefix. */
    public void deleteByPathPrefix(String prefix) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM nodes_fts WHERE rowid IN ("
                + "SELECT rowid FROM nodes_fts WHERE path LIKE ?)")) {
            ps.setString(1, prefix + "%");
            ps.executeUpdate();
        }
    }

    /**
     * Searches nodes_fts for rows whose filename matches the query (trigram substring).
     * Optionally scoped to a project/source by joining against nodes.project_id.
     * {@code sourceName} may be a single name or a comma-separated list; all matched sources
     * are included.
     *
     * @param query      substring to search for in filename (and path as fallback)
     * @param sourceName project name filter; null/blank = all projects; comma-sep for multiple
     * @param limit      max rows to return
     */
    public List<Entry> search(String query, String sourceName, int limit) throws SQLException {
        return searchBySources(query, lynxindex.commands.SearchCommand.parseSources(sourceName), limit);
    }

    /** True if the query contains a glob wildcard ('*' or '?'). Delegates to {@link FileGlob#isGlob} (single glob rule set). */
    public static boolean isGlob(String query) {
        return FileGlob.isGlob(query);
    }

    /** Translates a glob into a LIKE pattern. Delegates to {@link FileGlob#globToLike}. */
    public static String globToLike(String glob) {
        return FileGlob.globToLike(glob);
    }

    /** Shortest substring the trigram index can MATCH; shorter non-glob terms use a LIKE scan. */
    static final int MIN_TRIGRAM_CHARS = 3;

    /** Shared match predicate (SQL fragment + string params) used by search and countBySource. */
    private record Predicate(String cond, List<String> params) {}

    private static Predicate buildPredicate(String query, boolean aliased) {
        // Ticket 1910: '*' / '?' switch to glob mode (indexed LIKE on the trigram table);
        // otherwise the original FTS5 MATCH substring path is used unchanged.
        boolean glob = isGlob(query);
        String cond;
        List<String> condParams = new ArrayList<>();
        String ftsPrefix = aliased ? "f." : "";
        if (!glob && query.codePointCount(0, query.length()) < MIN_TRIGRAM_CHARS) {
            // Ticket 2840: a trigram MATCH needs at least 3 characters; a shorter term matched
            // nothing. Same substring semantics (filename or path) via LIKE; a full scan, which is
            // fine for 1-2 characters. LIKE folds ASCII letters only (MATCH folds Unicode).
            String like = "%" + globToLike(query) + "%";
            cond = "(" + ftsPrefix + "filename LIKE ? ESCAPE '\\' OR " + ftsPrefix + "path LIKE ? ESCAPE '\\')";
            condParams.add(like);
            condParams.add(like);
        } else if (!glob) {
            // FTS5 query syntax: wrap in double quotes so dots/special chars are treated literally
            cond = "nodes_fts MATCH ?";
            condParams.add("\"" + query.replace("\"", "\"\"") + "\"");
        } else {
            String like = globToLike(query);
            // ESCAPE disables the trigram index (full scan), so only add it when needed.
            String esc = query.matches("(?s).*[_%\\\\].*") ? " ESCAPE '\\'" : "";
            if (query.indexOf('/') >= 0) {
                // whole path; paths are project-prefixed (linux/...), so also accept the pattern
                // anchored at any directory boundary (drivers/net/*.c matches linux/drivers/net/a.c)
                cond = "(" + ftsPrefix + "path LIKE ?" + esc + " OR " + ftsPrefix + "path LIKE ?" + esc + ")";
                condParams.add(like);
                condParams.add("%/" + like);
            } else {
                cond = ftsPrefix + "filename LIKE ?" + esc;
                condParams.add(like);
            }
        }
        return new Predicate(cond, condParams);
    }

    /**
     * Ticket 1950: number of matching files per source (same predicate as {@link #search}, no limit),
     * computed by a single SQL GROUP BY. Sorted by count descending, then source name.
     * Returns a map source name -> count (insertion-ordered); sources with zero matches are absent.
     */
    public java.util.LinkedHashMap<String, Long> countBySource(String query, String sourceName) throws SQLException {
        List<String> sources = lynxindex.commands.SearchCommand.parseSources(sourceName);
        Predicate pr = buildPredicate(query, true);
        String sql = "SELECT p.name, COUNT(*) AS c FROM nodes_fts f"
            + " CROSS JOIN nodes n ON n.id = f.rowid"
            + " CROSS JOIN projects p ON p.id = n.project_id"
            + " WHERE " + pr.cond();
        if (sources != null && !sources.isEmpty()) {
            sql += " AND p.name IN (" + sources.stream().map(s -> "?").collect(Collectors.joining(", ")) + ")";
        }
        sql += " GROUP BY p.name ORDER BY c DESC, p.name";
        java.util.LinkedHashMap<String, Long> result = new java.util.LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int idx = 1;
            for (String cp : pr.params()) ps.setString(idx++, cp);
            if (sources != null) for (String s : sources) ps.setString(idx++, s);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.put(rs.getString(1), rs.getLong(2));
            }
        }
        return result;
    }

    private List<Entry> searchBySources(String query, List<String> sources, int limit) throws SQLException {
        boolean filterSource = sources != null && !sources.isEmpty();
        Predicate pr = buildPredicate(query, filterSource);
        String cond = pr.cond();
        List<String> condParams = pr.params();

        // CROSS JOIN pins the join order: the FTS5 MATCH drives, nodes/projects are probed by rowid.
        // With a plain JOIN (and no sqlite_stat1) the planner starts at projects -> nodes (all rows
        // of the project, ~1M for the kernel) and probes the FTS table per node: ~4-20 s. Ticket 1690.
        String sql;
        if (!filterSource) {
            sql = "SELECT rowid, filename, path, (SELECT skip_reason FROM nodes WHERE id = nodes_fts.rowid), (SELECT size_bytes FROM nodes WHERE id = nodes_fts.rowid), (SELECT hash FROM nodes WHERE id = nodes_fts.rowid) FROM nodes_fts"
                + " WHERE " + cond
                + " LIMIT ?";
        } else if (sources.size() == 1) {
            sql = "SELECT f.rowid, f.filename, f.path, n.skip_reason, n.size_bytes, n.hash FROM nodes_fts f"
                + " CROSS JOIN nodes n ON n.id = f.rowid"
                + " CROSS JOIN projects p ON p.id = n.project_id"
                + " WHERE " + cond
                + " AND p.name = ?"
                + " LIMIT ?";
        } else {
            String placeholders = sources.stream().map(s -> "?")
                .collect(Collectors.joining(", "));
            sql = "SELECT f.rowid, f.filename, f.path, n.skip_reason, n.size_bytes, n.hash FROM nodes_fts f"
                + " CROSS JOIN nodes n ON n.id = f.rowid"
                + " CROSS JOIN projects p ON p.id = n.project_id"
                + " WHERE " + cond
                + " AND p.name IN (" + placeholders + ")"
                + " LIMIT ?";
        }

        List<Entry> results = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int idx = 1;
            for (String cp : condParams) ps.setString(idx++, cp);
            if (filterSource) {
                for (String s : sources) ps.setString(idx++, s);
            }
            ps.setInt(idx, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    results.add(new Entry(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        longOrNull(rs, 5), longOrNull(rs, 6)));
                }
            }
        }
        return results;
    }

    private static Long longOrNull(ResultSet rs, int col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }
}
