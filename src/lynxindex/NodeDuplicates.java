// @file_purpose Read-only SQL on nodes for the duplicates command: groups of files with equal CRC32 hash and size, member paths, NULL-hash count.
// @keywords duplicates duplicate files CRC32 hash size_bytes wasted bytes groups NodeDuplicates read-only
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds files with identical CRC32 {@code nodes.hash} and {@code size_bytes} (ticket 2260).
 * Never writes. A match is a strong hint, not proof (CRC32 collisions are possible).
 * {@code sources} scopes to those project names; empty/null scans the whole database.
 */
public class NodeDuplicates {

    /** One duplicate group; {@code wasted} = (copies - 1) * size. */
    public record Group(long hash, long size, long copies, long wasted) {}

    /** Totals over ALL groups matching the filter (not limited): groups, files, wasted bytes. */
    public record Totals(long groups, long files, long wasted) {}

    private final Connection conn;

    public NodeDuplicates(Connection conn) { this.conn = conn; }

    private static String scope(List<String> sources) {
        StringBuilder sb = new StringBuilder(" FROM nodes n JOIN projects p ON p.id = n.project_id WHERE n.type_id = ")
            .append(Nodes.TYPE_FILE);
        if (sources != null && !sources.isEmpty()) {
            sb.append(" AND p.name IN (");
            for (int i = 0; i < sources.size(); i++) sb.append(i == 0 ? "?" : ", ?");
            sb.append(")");
        }
        return sb.toString();
    }

    private static int bindSources(PreparedStatement ps, List<String> sources) throws SQLException {
        int idx = 1;
        if (sources != null) for (String s : sources) ps.setString(idx++, s);
        return idx;
    }

    private static final String HASHED = " AND n.hash IS NOT NULL AND n.size_bytes >= ?";
    private static final String GROUPING = " GROUP BY n.hash, n.size_bytes HAVING COUNT(*) > 1";

    /** Duplicate groups ordered by wasted bytes descending, at most {@code limit}. */
    public List<Group> findGroups(List<String> sources, long minSize, int limit) throws SQLException {
        String sql = "SELECT n.hash, n.size_bytes, COUNT(*) AS copies, SUM(n.size_bytes) - n.size_bytes AS wasted"
            + scope(sources) + HASHED + GROUPING + " ORDER BY wasted DESC, n.hash LIMIT ?";
        List<Group> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int idx = bindSources(ps, sources);
            ps.setLong(idx++, minSize);
            ps.setInt(idx, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Group(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
            }
        }
        return out;
    }

    /** Totals over all duplicate groups (ignoring the group limit). */
    public Totals totals(List<String> sources, long minSize) throws SQLException {
        String sql = "SELECT COUNT(*), COALESCE(SUM(c), 0), COALESCE(SUM(w), 0) FROM ("
            + "SELECT COUNT(*) AS c, SUM(n.size_bytes) - n.size_bytes AS w"
            + scope(sources) + HASHED + GROUPING + ")";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int idx = bindSources(ps, sources);
            ps.setLong(idx, minSize);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new Totals(rs.getLong(1), rs.getLong(2), rs.getLong(3));
            }
        }
    }

    /** Paths of at most {@code cap} files of one group, ordered by path. */
    public List<String> groupPaths(List<String> sources, Group g, int cap) throws SQLException {
        String sql = "SELECT n.path" + scope(sources) + " AND n.hash = ? AND n.size_bytes = ? ORDER BY n.path LIMIT ?";
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int idx = bindSources(ps, sources);
            ps.setLong(idx++, g.hash());
            ps.setLong(idx++, g.size());
            ps.setInt(idx, cap);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
        }
        return out;
    }

    /** Number of file nodes in scope with hash IS NULL (not comparable; a refresh of the source stores the hash). */
    public long countNullHash(List<String> sources) throws SQLException {
        String sql = "SELECT COUNT(*)" + scope(sources) + " AND n.hash IS NULL";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bindSources(ps, sources);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }
}
