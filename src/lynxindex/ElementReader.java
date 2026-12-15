// @file_purpose Read-only read_element lookup (ticket 2443): resolves one element by name and returns its source lines, or lists the candidates.
// @keywords ElementReader read_element ElementQueries max_lines doc comment candidates file UID line numbers FileLines resolveDiskPath
package lynxindex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static lynxindex.ElementQueries.*;

/** The read_element part of {@link ElementQueries} (ticket 2443); {@link ElementQueries#readElement} delegates here. */
final class ElementReader {

    private ElementReader() { }

    /**
     * Resolves one element like {@link ElementQueries#find} and returns its source (doc comment included) with line numbers.
     * Several matches: only the candidates are listed. The text is read from disk. {@code printLineNumbers} false prints the raw lines (ticket 3015).
     *
     * @param path exact project-prefixed file path, or null
     * @param maxLinesArg default 150, max 1000
     * @throws BadRequest for a blank name, bad max_lines or kind, or an unreadable file
     */
    static String readElement(Connection conn, String name, String path, String kind, List<String> sources,
                                     Integer maxLinesArg, boolean printLineNumbers, long timeoutMs) throws BadRequest, SQLException {
        if (name == null || name.isBlank()) throw new BadRequest("name is empty: give a simple, partial or qualified name");
        name = name.strip();
        if (maxLinesArg != null && maxLinesArg < 1) throw new BadRequest("max_lines must be at least 1 (default " + READ_DEFAULT_MAX_LINES + ", max " + READ_MAX_LINES + ")");
        int maxLines = maxLinesArg == null ? READ_DEFAULT_MAX_LINES : Math.min(maxLinesArg, READ_MAX_LINES);
        String pathArg = path == null || path.isBlank() ? null : path.strip();
        List<String> kinds = parseKinds(kind);
        long deadline = deadline(timeoutMs);

        List<Match> found = null;
        Query exact = exactQuery(name, kinds, sources, pathArg, DEFAULT_LIMIT);
        if (exact != null) {
            found = run(conn, exact, deadline, timeoutMs);
            if (found.isEmpty()) found = null;
        }
        if (found == null) found = run(conn, scanQuery(name, kinds, sources, pathArg, DEFAULT_LIMIT), deadline, timeoutMs);

        if (found.isEmpty()) {
            return "no element named " + name + (pathArg == null ? "" : " in " + pathArg)
                + " (elements exist only for parsed files; try " + PN.find_element + ", " + PN.grep + " or " + PN.search + ")";
        }
        if (found.size() > 1) {
            boolean more = found.size() > DEFAULT_LIMIT;
            List<Match> shown = more ? found.subList(0, DEFAULT_LIMIT) : found;
            StringBuilder sb = new StringBuilder();
            long lastFile = -1;
            for (Match m : shown) {            // ticket 3030: the file UID heads each file group, as in find_element
                if (m.fileId() != lastFile) {
                    sb.append(Uid.format(Uid.Kind.FILE, m.fileId())).append('\n');
                    lastFile = m.fileId();
                }
                sb.append(m.line()).append('\n');
            }
            sb.append('(').append(more ? DEFAULT_LIMIT + "+" : String.valueOf(shown.size()))
              .append(" matches: repeat with path=... or a fuller name)");
            return sb.toString();
        }
        Match m = found.get(0);
        String projectName;
        String projectPath;
        try (PreparedStatement ps = conn.prepareStatement("SELECT name, path FROM projects WHERE id = ?")) {
            ps.setLong(1, m.projectId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new BadRequest("Unknown project for " + m.path());
                projectName = rs.getString(1);
                projectPath = rs.getString(2);
            }
        }
        int total = m.to() - m.from() + 1;
        int to = total > maxLines ? m.from() + maxLines - 1 : m.to();
        FileLines.Slice slice;
        try {
            slice = FileLines.range(NodeItemIterator.resolveDiskPath(new Projects.Entry(m.projectId(), projectName, projectPath, null, null), m.path()), m.from(), to);
        } catch (FileLines.ReadError e) {
            throw new BadRequest(e.getMessage());
        }
        // Ticket 3030: header line 'path:S-E kind name' as before, then 'uid: F-x' as in read_file_lines.
        StringBuilder sb = new StringBuilder(m.line()).append('\n');
        sb.append("uid: ").append(Uid.format(Uid.Kind.FILE, m.fileId())).append('\n');
        sb.append(FileLines.number(slice.lines(), slice.from(), printLineNumbers));
        if (total > maxLines) {
            sb.append(String.format("(element has %,d lines; showing first %d; use " + PN.outline + "(path) or " + PN.read_file_lines + "(path, start_line=a, end_line=b))",
                total, maxLines));
        }
        return sb.toString().stripTrailing();
    }
}
