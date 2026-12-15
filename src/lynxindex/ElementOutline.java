// @file_purpose Read-only outline of one file (ticket 2442): one statement for all elements, tree built in Java with Go/Rust re-nesting, name shortening, text formatting.
// @keywords ElementOutline outline tree depth parent_id re-nest shorten qualified_name doc first line limit kind ElementQueries
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** The outline part of {@link ElementQueries} (ticket 2442); {@link ElementQueries#outline} delegates here. */
final class ElementOutline {

    private static final int MAX_NAME_CHARS = ElementQueries.MAX_NAME_CHARS;

    private ElementOutline() { }

    static final int OUTLINE_DEFAULT_LIMIT = 300;
    static final int OUTLINE_MAX_LIMIT = 1000;
    static final int MAX_DOC_CHARS = 80;
    private static final Set<String> NEST_TYPES = Set.of("cls", "st", "ifc", "enm");

    /** The file lookup of {@link #outline}: id, node type and parse error of one path. */
    static final String OUTLINE_NODE_SQL =
        "SELECT n.id, n.type_id, pf.error, CASE WHEN n.state_id = 5 THEN COALESCE(n.skip_reason, '?') END FROM nodes n LEFT JOIN parsed_files pf ON pf.file_id = n.id WHERE n.path = ?";

    /** The one statement that reads every element of a file; the tree is built from it in Java. */
    static final String OUTLINE_SQL =
        "SELECT e.id, e.parent_id, e.kind, e.qualified_name, e.start_line, e.end_line,"
        + " CASE WHEN ? = 1 THEN substr(e.doc_text, 1, 400) END FROM elements e WHERE e.file_id = ?"
        + " ORDER BY e.start_line, e.id";

    private record OutlineRow(long id, Long parent, String kind, String qn, int start, int end, String doc) { }

    private static final class Node {
        final OutlineRow row;
        final List<Node> kids = new ArrayList<>();
        Node(OutlineRow row) { this.row = row; }
    }

    /** Name without its signature, in dotted form ({@code ::} and the protected tokens handled). */
    private static String baseName(String qn) {
        String p = ElementQueries.protect(qn);
        int paren = p.indexOf('(');
        return paren >= 0 ? p.substring(0, paren) : p;
    }

    /** Shortens {@code qn} by the qualified name of the line it is shown under; a root keeps its full name. */
    static String shorten(String qn, String parentQn) {
        if (parentQn == null) return qn;
        String base = parentQn;
        int paren = base.indexOf('(');
        if (paren >= 0 && !base.startsWith("(anonymous)")) base = base.substring(0, paren);
        // Try the parent's full name, its name without signature, then its enclosing qualifiers (anonymous classes
        // such as pkg.Outer$1 sit under pkg.Outer.method()).
        for (String cand = base; !cand.isEmpty(); ) {
            for (String sep : new String[]{".", "::"}) {
                String pre = cand + sep;
                if (qn.startsWith(pre) && qn.length() > pre.length()) return qn.substring(pre.length());
            }
            int a = cand.lastIndexOf('.');
            int b = cand.lastIndexOf("::");
            int cut = Math.max(a, b);
            if (cut <= 0) break;
            cand = cand.substring(0, cut);
        }
        return qn;
    }

    /** Re-nests Go and Rust methods (parent absent or a namespace, name = type name + one segment) under their type. */
    private static Map<Long, Long> renest(List<OutlineRow> rows) {
        Map<String, Long> types = new HashMap<>();
        Map<Long, OutlineRow> byId = new HashMap<>();
        for (OutlineRow r : rows) {
            byId.put(r.id(), r);
            if (NEST_TYPES.contains(r.kind())) types.putIfAbsent(baseName(r.qn()), r.id());
        }
        Map<Long, Long> parent = new HashMap<>();
        for (OutlineRow r : rows) {
            Long par = r.parent();
            if (par != null && !byId.containsKey(par)) par = null;
            boolean callable = r.kind().equals("mth") || r.kind().equals("ctor");
            if (callable && (par == null || byId.get(par).kind().equals("ns"))) {
                String b = baseName(r.qn());
                int dot = b.lastIndexOf('.');
                if (dot > 0) {
                    Long t = types.get(b.substring(0, dot));
                    if (t != null && t != r.id()) par = t;
                }
            }
            if (par != null) parent.put(r.id(), par);
        }
        return parent;
    }

    /** Renders one element name: whitespace collapsed, cut at {@link #MAX_NAME_CHARS}. */
    private static String cutName(String name) {
        name = name.replaceAll("\\s+", " ");
        return name.length() > MAX_NAME_CHARS ? name.substring(0, MAX_NAME_CHARS) + "..." : name;
    }

    private static String firstDocLine(String doc) {
        if (doc == null) return null;
        for (String l : doc.split("\\R")) {
            String t = l.strip().replaceAll("\\s+", " ");
            if (!t.isEmpty()) return t.length() > MAX_DOC_CHARS ? t.substring(0, MAX_DOC_CHARS) : t;
        }
        return null;
    }

    /**
     * Outline of one file as an indented tree (text answer). Two statements per call, independent of the number of
     * elements: the node lookup and one read of all the file's elements (tree built in Java, which also does the
     * Go/Rust re-nesting).
     *
     * @param depth maximum depth shown (0 = roots only), null for all
     * @throws ElementQueries.BadRequest for an unknown path or a directory, a bad depth, limit or kind
     */
    static String outline(Connection conn, String path, Integer depth, String kind, boolean doc,
                                 Integer limitArg, long timeoutMs) throws ElementQueries.BadRequest, SQLException {
        if (path == null || path.isBlank()) throw new ElementQueries.BadRequest("path is empty: give a project-prefixed file path");
        path = path.strip();
        if (depth != null && depth < 0) throw new ElementQueries.BadRequest("depth must be 0 or more (0 = only the top level)");
        if (limitArg != null && limitArg < 1) throw new ElementQueries.BadRequest("limit must be at least 1 (default " + OUTLINE_DEFAULT_LIMIT + ", max " + OUTLINE_MAX_LIMIT + ")");
        int limit = limitArg == null ? OUTLINE_DEFAULT_LIMIT : Math.min(limitArg, OUTLINE_MAX_LIMIT);
        boolean capped = limitArg != null && limitArg > OUTLINE_MAX_LIMIT;
        List<String> kinds = ElementQueries.parseKinds(kind);

        long fileId;
        String parseError;
        try (PreparedStatement ps = conn.prepareStatement(OUTLINE_NODE_SQL)) {
            ps.setString(1, path);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(2) == Nodes.TYPE_DIR) throw new ElementQueries.BadRequest("Unknown or not-indexed path: " + path);
                if (rs.getString(4) != null) {
                    throw new ElementQueries.BadRequest("file not indexed: " + rs.getString(4) + " (" + path + " is known by name only; its content is not indexed or readable through this tool)");
                }
                fileId = rs.getLong(1);
                parseError = rs.getString(3);
            }
        }

        List<OutlineRow> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(OUTLINE_SQL)) {
            ps.setInt(1, doc ? 1 : 0);
            ps.setLong(2, fileId);
            AtomicBoolean timedOut = new AtomicBoolean(false);
            var task = ReadOnlySql.watch(ps, timedOut, timeoutMs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long pid = rs.getLong(2);
                    rows.add(new OutlineRow(rs.getLong(1), rs.wasNull() ? null : pid, rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getInt(6), rs.getString(7)));
                }
            } catch (SQLException e) {
                if (timedOut.get()) {
                    throw new SQLException("outline stopped after " + (timeoutMs / 1000.0) + " s timeout; narrow it with depth or kind, or raise config key "
                        + ReadOnlySql.ELEMENT_TIMEOUT_KEY);
                }
                throw e;
            } finally {
                task.cancel(false);
            }
        }
        // Ticket 3030: header lines 'path:' and 'uid:' as in read_file_lines, before the tree or the no-elements text.
        String header = "path: " + path + "\nuid: " + Uid.format(Uid.Kind.FILE, fileId) + "\n";
        if (rows.isEmpty()) {
            return header + "no elements in " + path + " (the file is not parsed, has no structure or is of an unsupported language"
                + (parseError == null ? "" : "; parse error: " + parseError) + "; try " + PN.read_file_lines + " or " + PN.grep + ")";
        }

        Map<Long, Long> parentOf = renest(rows);
        Map<Long, Node> nodes = new HashMap<>();
        for (OutlineRow r : rows) nodes.put(r.id(), new Node(r));
        List<Node> roots = new ArrayList<>();
        for (OutlineRow r : rows) {          // rows are ordered by (start_line, id): kids stay in that order
            Long par = parentOf.get(r.id());
            if (par == null) roots.add(nodes.get(r.id()));
            else nodes.get(par).kids.add(nodes.get(r.id()));
        }

        StringBuilder sb = new StringBuilder(header);
        int[] total = {0};
        walk(roots, null, 0, depth == null ? Integer.MAX_VALUE : depth, kinds, doc, limit, sb, total);
        if (total[0] == 0) {
            return header + "no elements of kind " + kind.strip() + " in " + path + " (the file has " + rows.size() + " elements)";
        }
        if (total[0] > limit) {
            sb.append('(').append(total[0]).append(" elements; first ").append(limit).append(" shown; use depth, kind or " + PN.find_element + ")");
        } else {
            sb.setLength(sb.length() - 1);   // drop the last newline
        }
        if (capped) sb.append("\n(requested limit capped to ").append(OUTLINE_MAX_LIMIT).append(')');
        return sb.toString();
    }

    private static void walk(List<Node> level, String shownParent, int depth, int maxDepth, List<String> kinds, boolean doc,
                             int limit, StringBuilder sb, int[] total) {
        for (Node n : level) {
            OutlineRow r = n.row;
            boolean visible = kinds == null || kinds.contains(r.kind());
            if (!visible) {
                walk(n.kids, shownParent, depth, maxDepth, kinds, doc, limit, sb, total);
                continue;
            }
            if (depth > maxDepth) continue;
            if (total[0]++ < limit) {
                sb.append("  ".repeat(depth)).append(String.format("%-3s", r.kind())).append("  ")
                  .append(cutName(shorten(r.qn(), shownParent))).append("  ").append(r.start()).append('-').append(r.end());
                String d = doc ? firstDocLine(r.doc()) : null;
                if (d != null) sb.append("  -- ").append(d);
                sb.append('\n');
            }
            if (depth < maxDepth) walk(n.kids, r.qn(), depth + 1, maxDepth, kinds, doc, limit, sb, total);
        }
    }
}
