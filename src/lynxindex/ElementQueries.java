// @file_purpose Read-only element lookups for the find_element (2441) and outline (2442) tools: name normalisation, kind words, GLOB prefilter + boundary match, members, text formatting.
// @keywords ElementQueries find_element qualified_name simple_name idx_elements_simple deadline slow GLOB idx_elements_qname members kind words limit FROM TO doc_start_line operator anonymous outline tree depth parent_id re-nest
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Data access for name-based element lookups, shared by the element tools (#2441 find_element, #2442 outline, later #2443).
 * It only reads: the caller passes a connection (normally {@link ReadOnlySql#openReadOnly}) and owns its lifetime.
 * A find_element or read_element call runs under one {@link ReadOnlySql#elementTimeoutMs()} deadline (config key
 * database.query_timeout_seconds) shared by all its statements (ticket 2860).
 *
 * <p>Name rule: the query is normalised ({@code ::} to {@code .}, the tokens {@code (anonymous)} and
 * {@code operator()} protected so their parentheses are not read as a signature). Without a parenthesis it is
 * compared with the stored name <i>without</i> its signature, from a separator boundary to the end:
 * {@code base GLOB P OR base GLOB '*.'||P}. With a parenthesis the whole normalised stored name is compared.
 * {@code LIKE} is never used (case-insensitive, defeats the index). The candidates are materialised once: an index
 * lookup on {@code elements.simple_name} (schema v20) when the name has no {@code *} before its signature, otherwise
 * {@code qualified_name GLOB '*lastSegment*'}, a covering scan of the unique index.
 */
public final class ElementQueries {

    /** Longest qualified name shown, in characters; longer names end with "..." (same bound as the IN column). */
    public static final int MAX_NAME_CHARS = HitElements.MAX_NAME_CHARS;
    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 200;
    public static final int MAX_MEMBERS = 100;

    private static final Set<String> KIND_CODES = Set.of("cls", "ifc", "st", "enm", "ev", "mth", "fn", "ctor",
        "fld", "prp", "ns", "hdg", "cb");
    private static final Set<String> TYPE_LIKE = Set.of("cls", "ifc", "st", "enm", "ns");

    private ElementQueries() { }

    /** A user error (bad name, kind or limit); the message is shown as is. */
    public static final class BadRequest extends Exception {
        public BadRequest(String message) { super(message); }
    }

    /** One match: {@code from} already includes the doc comment; {@code fileId} is the id of the file node (UID {@code F-...}). */
    public record Match(long id, long projectId, long fileId, String path, int from, int to, String kind, String name) {
        String line() { return path + ":" + from + "-" + to + " " + kind + " " + name; }
    }

    /** A SQL statement with its positional parameters (also used by the plan tests). */
    public record Query(String sql, List<Object> params) { }

    // =====================================================================
    // Name and kind handling
    // =====================================================================

    /** {@code ::} becomes {@code .}; the parenthesised name tokens are protected. */
    static String protect(String s) {
        return s.replace("(anonymous)", "~anon~").replace("operator()", "operator~").replace("::", ".");
    }

    /** SQL expression form of {@link #protect}. */
    private static String protectSql(String col) {
        return "replace(replace(replace(" + col + ",'(anonymous)','~anon~'),'operator()','operator~'),'::','.')";
    }

    /** Escapes GLOB metacharacters other than {@code *}, which stays the wildcard. */
    static String globEscape(String s) {
        return s.replace("[", "[[]").replace("?", "[?]");
    }

    /** Expands the kind words and validates codes. Null or blank gives null (default: everything but ns). */
    public static List<String> parseKinds(String kind) throws BadRequest {
        if (kind == null || kind.isBlank()) return null;
        Set<String> out = new LinkedHashSet<>();
        for (String raw : kind.trim().replaceFirst("^\\[(.*)]$", "$1").split("[,\\s]+")) {
            String k = raw.replace("\"", "").replace("'", "").trim();
            if (k.isEmpty()) continue;
            switch (k) {
                case "type" -> out.addAll(List.of("cls", "ifc", "st", "enm"));
                case "callable" -> out.addAll(List.of("mth", "fn", "ctor"));
                case "field" -> out.addAll(List.of("fld", "prp", "ev"));
                default -> {
                    if (!KIND_CODES.contains(k)) {
                        throw new BadRequest("Unknown kind: " + k + ". Use codes (" + String.join(" ", new java.util.TreeSet<>(KIND_CODES))
                            + ") or the words type, callable, field");
                    }
                    out.add(k);
                }
            }
        }
        return out.isEmpty() ? null : new ArrayList<>(out);
    }

    // =====================================================================
    // SQL
    // =====================================================================

    private static final String SELECT_COLS =
        "n.path, MIN(e.start_line, COALESCE(e.doc_start_line, e.start_line)) AS from_line, e.end_line, e.kind,"
        + " substr(e.qualified_name, 1, " + MAX_NAME_CHARS + ") AS nm, length(e.qualified_name) AS nmlen,"
        + " e.id, n.project_id, e.start_line, n.id AS file_id";

    private static String placeholders(int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(i == 0 ? "?" : ",?");
        return b.toString();
    }

    private static String filters(String kindCol, String projCol, List<String> kinds, List<String> sources, List<Object> params) {
        return filters(kindCol, projCol, kinds, sources, null, params);
    }

    private static String filters(String kindCol, String projCol, List<String> kinds, List<String> sources, String path, List<Object> params) {
        StringBuilder w = new StringBuilder();
        if (path != null) {
            w.append(" AND n.path = ?");
            params.add(path);
        }
        if (kinds == null) {
            w.append(" AND ").append(kindCol).append(" <> 'ns'");
        } else {
            w.append(" AND ").append(kindCol).append(" IN (").append(placeholders(kinds.size())).append(')');
            params.addAll(kinds);
        }
        if (sources != null && !sources.isEmpty()) {
            w.append(" AND ").append(projCol).append(" IN (SELECT id FROM projects WHERE name IN (")
             .append(placeholders(sources.size())).append("))");
            params.addAll(sources);
        }
        return w.toString();
    }

    /**
     * Exact full-name lookup through {@code idx_elements_qname}: equality, plus the range
     * {@code >= 'x(' AND < 'x)'} for every overload when {@code sig} is false. Null when the name has no
     * separator (a simple name is not a full name) or contains a wildcard.
     */
    public static Query exactQuery(String name, List<String> kinds, List<String> sources, int limit) {
        return exactQuery(name, kinds, sources, null, limit);
    }

    /** As above, restricted to the file {@code path} (exact, project-prefixed) when not null. */
    public static Query exactQuery(String name, List<String> kinds, List<String> sources, String path, int limit) {
        if (name.contains("*")) return null;
        String dotted = protect(name);
        if (!dotted.contains(".")) return null;
        boolean sig = dotted.contains("(");
        Set<String> forms = new LinkedHashSet<>();
        forms.add(name);
        forms.add(dotted.replace("~anon~", "(anonymous)").replace("operator~", "operator()"));
        forms.add(dotted.replace("~anon~", "(anonymous)").replace("operator~", "operator()").replace(".", "::"));
        List<Object> params = new ArrayList<>();
        StringBuilder cond = new StringBuilder();
        for (String f : forms) {
            if (cond.length() > 0) cond.append(" OR ");
            if (sig) {
                cond.append("e.qualified_name = ?");
                params.add(f);
            } else {
                cond.append("e.qualified_name = ? OR (e.qualified_name >= ? AND e.qualified_name < ?)");
                params.add(f);
                params.add(f + "(");
                params.add(f + ")");
            }
        }
        String sql = "SELECT " + SELECT_COLS + " FROM elements e JOIN nodes n ON n.id = e.file_id WHERE (" + cond + ")"
            + filters("e.kind", "n.project_id", kinds, sources, path, params)
            + " ORDER BY n.path, e.start_line, e.id LIMIT ?";
        params.add(limit + 1);
        return new Query(sql, params);
    }

    /**
     * Last segment of a name without its signature, the value of the generated column {@code elements.simple_name}
     * (schema v20, ticket 2860): {@code ::} read as {@code .}, cut at the first {@code (} with the tokens
     * {@code (anonymous)} and {@code operator()} protected, then the text after the last {@code .}.
     * Must give the same value as the SQL expression in {@code schema.sql} (tested).
     */
    public static String simpleName(String name) {
        String p = protect(name);
        int paren = p.indexOf('(');
        String head = paren >= 0 ? p.substring(0, paren) : p;
        return head.substring(head.lastIndexOf('.') + 1).replace("~anon~", "(anonymous)").replace("operator~", "operator()");
    }

    /** Scan lookup: GLOB prefilter on the last segment, then the boundary rule on the survivors. */
    public static Query scanQuery(String name, List<String> kinds, List<String> sources, int limit) {
        return scanQuery(name, kinds, sources, null, limit);
    }

    /**
     * As above, restricted to the file {@code path} (exact, project-prefixed) when not null.
     *
     * <p>Candidates (ticket 2860): when the name before its signature has no {@code *}, every match has that last
     * segment, so the candidates come from an index lookup {@code simple_name = ?} (idx_elements_simple). With a
     * {@code *} there (it may span separators) they come from {@code qualified_name GLOB '*seg*'}, a scan of all
     * elements, restricted to the given sources' files when {@code source} is set (prefix of the unique index).
     */
    public static Query scanQuery(String name, List<String> kinds, List<String> sources, String path, int limit) {
        String p = protect(name);
        int paren = p.indexOf('(');
        boolean sig = paren >= 0;
        String head = sig ? p.substring(0, paren) : p;
        String seg = head.substring(head.lastIndexOf('.') + 1).replace("~anon~", "(anonymous)").replace("operator~", "operator()");
        boolean indexed = !head.contains("*") && !seg.isEmpty();
        String pat = globEscape(p);
        String x = sig ? "t.pn" : "substr(t.pn, 1, instr(t.pn || '(', '(') - 1)";
        List<Object> params = new ArrayList<>();
        String cand;
        if (indexed) {
            cand = "simple_name = ?";
            params.add(seg);
        } else {
            cand = "qualified_name GLOB ?";
            params.add("*" + globEscape(seg) + "*");
            if (sources != null && !sources.isEmpty()) {
                cand += " AND file_id IN (SELECT n0.id FROM nodes n0 WHERE n0.project_id IN (SELECT id FROM projects WHERE name IN ("
                    + placeholders(sources.size()) + ")))";
                params.addAll(sources);
            }
        }
        params.add(pat);
        params.add("*." + pat);
        String sql = "WITH cand AS MATERIALIZED (SELECT id, file_id, kind, qualified_name AS qn FROM elements"
            + " WHERE " + cand + ")"
            + " SELECT " + SELECT_COLS
            + " FROM (SELECT id, file_id, kind, " + protectSql("qn") + " AS pn FROM cand) t"
            + " JOIN elements e ON e.id = t.id JOIN nodes n ON n.id = t.file_id"
            + " WHERE (" + x + " GLOB ? OR " + x + " GLOB ?)"
            + filters("t.kind", "n.project_id", kinds, sources, path, params)
            + " ORDER BY n.path, e.start_line, e.id LIMIT ?";
        params.add(limit + 1);
        return new Query(sql, params);
    }

    /**
     * Fallback for macro-style elements such as {@code TEST(Suite, Name)}, whose qualified name is the macro plus its
     * arguments: matches the name against the argument text (spaces ignored; {@code .} or {@code ::} between suite and
     * name stand for the comma). Null when the name has a parenthesis. Only used when the normal rule found nothing.
     * Candidates (ticket 2860) are the macro-style elements only, those whose {@link #simpleName} is an upper-case
     * macro name ({@code [A-Z_][A-Z0-9_]*}, e.g. TEST, TEST_F, BOOST_AUTO_TEST_CASE): a range of idx_elements_simple
     * instead of a scan of every element, so a miss stays cheap. Ordinary function signatures are not searched.
     */
    public static Query argsQuery(String name, List<String> kinds, List<String> sources, int limit) {
        if (name.contains("(")) return null;
        String pat = globEscape(name.replace("::", ".").replace(".", ",").replaceAll("\\s+", ""));
        if (pat.replace("*", "").replace(",", "").isEmpty()) return null;
        String chunk = "";
        for (String c : pat.split("[*,]")) if (c.length() > chunk.length()) chunk = c;
        List<Object> params = new ArrayList<>();
        String pre = "";
        if (!chunk.isEmpty()) {
            pre = " AND qualified_name GLOB ?";
        }
        String a = "t.a";
        String sql = "WITH cand AS MATERIALIZED (SELECT id, file_id, kind, qualified_name AS qn FROM elements"
            + " WHERE simple_name >= 'A' AND simple_name < '`' AND NOT simple_name GLOB '*[^A-Z0-9_]*'"
            + " AND qualified_name GLOB '*(*)'" + pre + ")"
            + " SELECT " + SELECT_COLS
            + " FROM (SELECT id, file_id, kind, replace(replace(substr(qn, instr(qn, '(') + 1), ' ', ''), char(10), '') AS a FROM cand) t"
            + " JOIN elements e ON e.id = t.id JOIN nodes n ON n.id = t.file_id"
            + " WHERE (" + a + " GLOB ? OR " + a + " GLOB ? OR " + a + " GLOB ? OR " + a + " GLOB ?)"
            + filters("t.kind", "n.project_id", kinds, sources, null, params)
            + " ORDER BY n.path, e.start_line, e.id LIMIT ?";
        List<Object> all = new ArrayList<>();
        if (!chunk.isEmpty()) all.add("*" + chunk + "*");
        all.add(pat + ")");
        all.add(pat + ",*");
        all.add("*," + pat + ")");
        all.add("*," + pat + ",*");
        all.addAll(params);
        all.add(limit + 1);
        return new Query(sql, all);
    }

    /**
     * Members of one match: children by parent id plus same-source elements named {@code name.x} / {@code name::x}.
     * The candidates are MATERIALIZED (ticket 2860): as a plain subquery SQLite flattened it and walked every file of
     * the project instead of the three index lookups (idx_elements_parent, two ranges of idx_elements_qname); CROSS JOIN
     * keeps the few candidates as the outer loop (nodes by primary key) instead of every node of the project.
     */
    private static String membersSql() {
        String pn = protectSql("e.qualified_name");
        return "WITH e AS MATERIALIZED (SELECT id, file_id, parent_id, kind, qualified_name, start_line, end_line, doc_start_line"
            + " FROM elements WHERE id <> ? AND (parent_id = ?"
            + " OR (qualified_name >= ? AND qualified_name < ?) OR (qualified_name >= ? AND qualified_name < ?)))"
            + " SELECT " + SELECT_COLS + " FROM e"
            + " CROSS JOIN nodes n ON n.id = e.file_id"
            + " WHERE n.project_id = ? AND (e.parent_id = ? OR ("
            + pn + " GLOB ? AND instr(substr(substr(" + pn + ", ?), 1, instr(substr(" + pn + ", ?) || '(', '(') - 1), '.') = 0))"
            + " ORDER BY n.path, e.start_line, e.id LIMIT ?";
    }

    private static List<Object> membersParams(Match m, String qn) {
        String dotted = protect(qn);
        List<Object> p = new ArrayList<>();
        p.add(m.id());
        p.add(m.id());
        p.add(qn + ".");
        p.add(qn + "/");
        p.add(qn + "::");
        p.add(qn + ":;");
        p.add(m.projectId());
        p.add(m.id());
        p.add(globEscape(dotted) + ".*");
        int rest = dotted.length() + 2;      // substr start of the text after "name."
        p.add(rest);
        p.add(rest);
        p.add(MAX_MEMBERS + 1);
        return p;
    }

    // =====================================================================
    // Execution
    // =====================================================================

    /** A call slower than this gets a hint in its footer (ticket 2860). */
    public static final long SLOW_MS = 2_000;

    /** Deadline in {@link System#nanoTime()} units, {@code timeoutMs} from now: one bound for the whole call. */
    static long deadline(long timeoutMs) {
        return System.nanoTime() + timeoutMs * 1_000_000L;
    }

    private static SQLException timeout(long timeoutMs) {
        return new SQLException(PN.find_element + " stopped after " + (timeoutMs / 1000.0)
            + " s timeout; narrow it with kind or source, or raise config key " + ReadOnlySql.ELEMENT_TIMEOUT_KEY);
    }

    /**
     * Runs one statement under the call's watchdog: it is interrupted when the call's {@code deadline} passes, so
     * the configured timeout bounds the whole call (exact, scan, fallback and member statements together), not
     * each statement on its own (ticket 2860).
     */
    static List<Match> run(Connection conn, Query q, long deadline, long timeoutMs) throws SQLException {
        long left = (deadline - System.nanoTime()) / 1_000_000L;
        if (left <= 0) throw timeout(timeoutMs);
        try (PreparedStatement ps = conn.prepareStatement(q.sql())) {
            for (int i = 0; i < q.params().size(); i++) {
                Object v = q.params().get(i);
                if (v instanceof Integer n) ps.setInt(i + 1, n);
                else if (v instanceof Long l) ps.setLong(i + 1, l);
                else ps.setString(i + 1, (String) v);
            }
            AtomicBoolean timedOut = new AtomicBoolean(false);
            var task = ReadOnlySql.watch(ps, timedOut, left);
            try (ResultSet rs = ps.executeQuery()) {
                List<Match> out = new ArrayList<>();
                while (rs.next()) {
                    String name = rs.getString(5).replaceAll("\\s+", " ");
                    if (rs.getInt(6) > MAX_NAME_CHARS) name += "...";
                    out.add(new Match(rs.getLong(7), rs.getLong(8), rs.getLong(10), rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getString(4), name));
                }
                return out;
            } catch (SQLException e) {
                if (timedOut.get()) throw timeout(timeoutMs);
                throw e;
            } finally {
                task.cancel(false);
            }
        }
    }

    /** Footer addition for a slow call, empty when the call took less than {@code slowMs}. */
    static String slowNote(long elapsedMs, long slowMs) {
        if (elapsedMs < slowMs) return "";
        return String.format(java.util.Locale.ROOT, "took %.1f s; to speed it up add source, or use a name without *", elapsedMs / 1000.0);
    }

    /**
     * Finds elements by name and renders the text answer.
     *
     * @param sources source names (already validated), null or empty for all
     * @param timeoutMs bound of the whole call
     * @throws BadRequest for a blank name, a bad limit or an unknown kind
     */
    public static String find(Connection conn, String name, String kind, List<String> sources, boolean members,
                              Integer limitArg, long timeoutMs) throws BadRequest, SQLException {
        return find(conn, name, kind, sources, members, limitArg, timeoutMs, SLOW_MS);
    }

    /** As above with the slow-call threshold {@code slowMs} (tests). */
    public static String find(Connection conn, String name, String kind, List<String> sources, boolean members,
                       Integer limitArg, long timeoutMs, long slowMs) throws BadRequest, SQLException {
        long t0 = System.nanoTime();
        long deadline = deadline(timeoutMs);
        if (name == null || name.isBlank()) throw new BadRequest("name is empty: give a simple, partial or qualified name");
        name = name.strip();
        if (limitArg != null && limitArg < 1) throw new BadRequest("limit must be at least 1 (default " + DEFAULT_LIMIT + ", max " + MAX_LIMIT + ")");
        int limit = limitArg == null ? DEFAULT_LIMIT : Math.min(limitArg, MAX_LIMIT);
        boolean capped = limitArg != null && limitArg > MAX_LIMIT;
        List<String> kinds = parseKinds(kind);

        List<Match> found = null;
        Query exact = exactQuery(name, kinds, sources, limit);
        if (exact != null) {
            found = run(conn, exact, deadline, timeoutMs);
            if (found.isEmpty()) found = null;
        }
        if (found == null) found = run(conn, scanQuery(name, kinds, sources, limit), deadline, timeoutMs);
        boolean viaArgs = false;
        if (found.isEmpty()) {
            Query aq = argsQuery(name, kinds, sources, limit);
            if (aq != null) {
                found = run(conn, aq, deadline, timeoutMs);
                viaArgs = !found.isEmpty();
            }
        }

        if (found.isEmpty()) {
            String slow = slowNote((System.nanoTime() - t0) / 1_000_000L, slowMs);
            return "no element named " + name + " (elements exist only for parsed files; try " + PN.grep + " or " + PN.search + ";"
                + " macro-style elements such as TEST(Suite, Name) are matched by their arguments, e.g. " + PN.find_element + "(\"Name\")"
                + " or " + PN.find_element + "(\"Suite.Name\"))" + (slow.isEmpty() ? "" : "\n(" + slow + ")");
        }
        boolean more = found.size() > limit;
        List<Match> shown = more ? found.subList(0, limit) : found;
        StringBuilder sb = new StringBuilder();
        boolean anyType = false;
        long lastFile = -1;
        for (Match m : shown) {
            if (m.fileId() != lastFile) {
                sb.append(Uid.format(Uid.Kind.FILE, m.fileId())).append('\n');
                lastFile = m.fileId();
            }
            sb.append(m.line()).append('\n');
            if (TYPE_LIKE.contains(m.kind())) anyType = true;
            if (members && TYPE_LIKE.contains(m.kind())) appendMembers(conn, m, deadline, timeoutMs, sb);
        }
        if (members && !anyType) {
            sb.append("(members apply to type-like matches only (cls ifc st enm ns); none of these matches is one, so no members are listed)\n");
        }
        sb.append('(').append(shown.size()).append(shown.size() == 1 ? " match" : " matches");
        if (viaArgs) sb.append("; matched in macro arguments, not in element names");
        if (more) sb.append("; limit ").append(limit).append(" hit, narrow with kind or source");
        if (capped) sb.append("; requested limit capped to ").append(MAX_LIMIT);
        String slow = slowNote((System.nanoTime() - t0) / 1_000_000L, slowMs);
        if (!slow.isEmpty()) sb.append("; ").append(slow);
        sb.append(')');
        return sb.toString();
    }

    private static void appendMembers(Connection conn, Match m, long deadline, long timeoutMs, StringBuilder sb) throws SQLException {
        String qn;
        try (PreparedStatement ps = conn.prepareStatement("SELECT qualified_name FROM elements WHERE id = ?")) {
            ps.setLong(1, m.id());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return;
                qn = rs.getString(1);
            }
        }
        List<Match> ms = run(conn, new Query(membersSql(), membersParams(m, qn)), deadline, timeoutMs);
        int n = Math.min(ms.size(), MAX_MEMBERS);
        long lastFile = m.fileId();
        for (int i = 0; i < n; i++) {
            Match x = ms.get(i);
            if (x.fileId() != lastFile) {      // members in another file (Go, Rust): name that file's UID
                sb.append("  ").append(Uid.format(Uid.Kind.FILE, x.fileId())).append('\n');
                lastFile = x.fileId();
            }
            sb.append("  ").append(x.line()).append('\n');
        }
        if (ms.size() > MAX_MEMBERS) sb.append("  (more members; first ").append(MAX_MEMBERS).append(" shown)\n");
        else if (n == 0) sb.append("  (no members)\n");
    }

    // =====================================================================
    // read_element (ticket 2443) and outline (ticket 2442): implemented in ElementReader and ElementOutline
    // =====================================================================

    public static final int READ_DEFAULT_MAX_LINES = 150;
    public static final int READ_MAX_LINES = 1000;

    /**
     * Resolves one element like {@link #find} and returns its source (doc comment included) with line numbers.
     * Several matches: only the candidates are listed. The text is read from disk.
     *
     * @param path exact project-prefixed file path, or null
     * @param maxLinesArg default 150, max 1000
     * @throws BadRequest for a blank name, bad max_lines or kind, or an unreadable file
     */
    public static String readElement(Connection conn, String name, String path, String kind, List<String> sources,
                                     Integer maxLinesArg, long timeoutMs) throws BadRequest, SQLException {
        return ElementReader.readElement(conn, name, path, kind, sources, maxLinesArg, true, timeoutMs);
    }

    /** Ticket 3015: {@link #readElement} with {@code printLineNumbers} (false prints the raw lines). */
    public static String readElement(Connection conn, String name, String path, String kind, List<String> sources,
                                     Integer maxLinesArg, boolean printLineNumbers, long timeoutMs) throws BadRequest, SQLException {
        return ElementReader.readElement(conn, name, path, kind, sources, maxLinesArg, printLineNumbers, timeoutMs);
    }

    /** The file lookup of {@link #outline}: id, node type and parse error of one path. */
    public static final String OUTLINE_NODE_SQL = ElementOutline.OUTLINE_NODE_SQL;

    /** The one statement that reads every element of a file; the tree is built from it in Java. */
    public static final String OUTLINE_SQL = ElementOutline.OUTLINE_SQL;

    /** Shortens {@code qn} by the qualified name of the line it is shown under; a root keeps its full name. */
    public static String shorten(String qn, String parentQn) {
        return ElementOutline.shorten(qn, parentQn);
    }

    /**
     * Outline of one file as an indented tree (text answer). Two statements per call, independent of the number of
     * elements: the node lookup and one read of all the file's elements (tree built in Java, which also does the
     * Go/Rust re-nesting).
     *
     * @param depth maximum depth shown (0 = roots only), null for all
     * @throws BadRequest for an unknown path or a directory, a bad depth, limit or kind
     */
    public static String outline(Connection conn, String path, Integer depth, String kind, boolean doc,
                                 Integer limitArg, long timeoutMs) throws BadRequest, SQLException {
        return ElementOutline.outline(conn, path, depth, kind, doc, limitArg, timeoutMs);
    }
}
