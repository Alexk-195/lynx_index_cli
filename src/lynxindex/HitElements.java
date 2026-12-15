// @file_purpose Finds the enclosing structural element (kind and qualified name) of each search hit's chunk with ONE indexed SQL query per result page (ticket 2560).
// @keywords HitElements innermost enclosing chunk overlap fallback labels MAX_NAME_CHARS sqlFor ROW_NUMBER
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Names the element a search hit sits in, so an agent can judge a hit without {@code read_file_lines}.
 *
 * <p><b>Rule (decided with measurements, ticket 2560).</b> Per chunk, among
 * the file's elements that overlap the chunk (kind {@code ns} excluded):
 * <ol>
 *   <li>If some element contains the chunk's start line, take the <i>innermost</i> one: largest
 *       {@code start_line}, then smallest range, then largest row id (a child is inserted after its parent).</li>
 *   <li>Otherwise (the chunk starts in a gap, a header comment or a doc comment before the first
 *       declaration) take the element with the largest overlap with the chunk, ties innermost.</li>
 *   <li>No such element (no elements for the file, a parse failure, or only {@code ns} coverage such as a
 *       package line or imports): no entry, the hit shows nothing.</li>
 * </ol>
 * Pure "most overlap" was rejected as the primary rule: it picks the enclosing class for most Java chunks
 * (the class always overlaps more than one method), which says less than the method the chunk starts in.
 *
 * <p>One statement per call: {@code chunks} joined to {@code elements} on {@code file_id} (the leading
 * column of the {@code elements} unique index), the winner per chunk chosen by a window function in SQL.
 * Nothing but the data-access layer's own {@link Connection} is used; the caller holds the read gate.
 */
public final class HitElements {

    /** Longest qualified name shown, in characters; longer names are cut and end with "...". */
    public static final int MAX_NAME_CHARS = 120;

    private static final java.util.concurrent.atomic.AtomicLong QUERIES = new java.util.concurrent.atomic.AtomicLong();

    private HitElements() { }

    /** Number of element queries run by this process so far (test seam: "one query per result page"). */
    public static long queriesRun() { return QUERIES.get(); }

    /** Builds the one query for {@code n} chunk ids (also used by the plan test). */
    public static String sqlFor(int n) {
        StringBuilder in = new StringBuilder();
        for (int i = 0; i < n; i++) in.append(i == 0 ? "?" : ",?");
        return "SELECT cid, kind, nm, nmlen FROM ("
            + " SELECT c.id AS cid, e.kind AS kind, substr(e.qualified_name, 1, " + MAX_NAME_CHARS + ") AS nm,"
            + " length(e.qualified_name) AS nmlen,"
            + " ROW_NUMBER() OVER (PARTITION BY c.id ORDER BY"
            + "  (e.start_line <= c.start_line) DESC,"
            + "  CASE WHEN e.start_line <= c.start_line THEN e.start_line"
            + "       ELSE MIN(e.end_line, c.end_line) - e.start_line END DESC,"
            + "  (e.end_line - e.start_line) ASC, e.id DESC) AS rn"
            + " FROM chunks c JOIN elements e ON e.file_id = c.file_id AND e.kind <> 'ns'"
            + "  AND e.start_line <= c.end_line AND e.end_line >= c.start_line"
            + " WHERE c.id IN (" + in + ")"
            + ") WHERE rn = 1";
    }

    /**
     * {@code chunk id -> "kind qualified.name"} for the hits that have an enclosing element. Hits without one
     * are absent. Runs no statement for an empty page and exactly one otherwise.
     */
    public static Map<Long, String> labels(Connection conn, List<MeiliClient.SearchHit> hits) throws SQLException {
        Set<Long> ids = new LinkedHashSet<>();
        for (MeiliClient.SearchHit h : hits) ids.add(h.id());
        Map<Long, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        QUERIES.incrementAndGet();
        try (PreparedStatement ps = conn.prepareStatement(sqlFor(ids.size()))) {
            int i = 1;
            for (long id : ids) ps.setLong(i++, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getLong(1), format(rs.getString(2), rs.getString(3), rs.getInt(4) > MAX_NAME_CHARS));
                }
            }
        }
        return out;
    }

    /** {@code kind name}, the name cut to {@link #MAX_NAME_CHARS} characters plus "..." when longer. */
    public static String label(String kind, String qualifiedName) {
        boolean cut = qualifiedName.length() > MAX_NAME_CHARS;
        return format(kind, cut ? qualifiedName.substring(0, MAX_NAME_CHARS) : qualifiedName, cut);
    }

    private static String format(String kind, String name, boolean cut) {
        String oneLine = name.replaceAll("\\s+", " ");
        return kind + " " + oneLine + (cut ? "..." : "");
    }
}
