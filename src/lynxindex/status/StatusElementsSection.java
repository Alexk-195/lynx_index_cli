// @file_purpose Status section: per-source element stats (parsed files, failed files, element count) and the failed-file list with messages (ticket 2403)
// @keywords status elements parsed_files failed error message element count per source MAX_FAILURES StatusElementsSection
package lynxindex.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Collects how far element indexing has come, per source. Read-only; the counts are grouped
 * subqueries over {@code parsed_files} and {@code elements} (the latter served by the
 * {@code (file_id, ...)} unique index), and the failed-file list is only read on request.
 */
public final class StatusElementsSection {
    /** Most failed files listed in the details view, across all sources. */
    public static final int MAX_FAILURES = 20;
    /** Error messages are cut to this length in the list. */
    private static final int MAX_MESSAGE = 200;

    /** One source: files with a parsed_files row, of which failed, and total element rows. */
    public record Row(String source, long parsedFiles, long failedFiles, long elements) {}
    /** One failed file with the message recorded in {@code parsed_files.error}. */
    public record Failure(String source, String path, String error) {}
    /** {@code error} non-null when the counts could not be read. */
    public record Result(List<Row> rows, List<Failure> failures, String error) {}

    private StatusElementsSection() {}

    /** @param sourceFilter null for all sources, else the set of source names to keep */
    public static Result collect(Connection conn, boolean withFailures, Set<String> sourceFilter) {
        List<Row> rows = new ArrayList<>();
        List<Failure> failures = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                 "SELECT p.name,"
                 + " (SELECT COUNT(*) FROM parsed_files pf JOIN nodes n ON n.id = pf.file_id WHERE n.project_id = p.id),"
                 + " (SELECT COUNT(*) FROM parsed_files pf JOIN nodes n ON n.id = pf.file_id"
                 + "   WHERE n.project_id = p.id AND pf.error IS NOT NULL),"
                 + " (SELECT COUNT(*) FROM elements e JOIN nodes n ON n.id = e.file_id WHERE n.project_id = p.id)"
                 + " FROM projects p ORDER BY p.name")) {
            while (rs.next()) {
                if (sourceFilter != null && !sourceFilter.contains(rs.getString(1))) continue;
                rows.add(new Row(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)));
            }
        } catch (SQLException e) {
            return new Result(List.of(), List.of(), e.getMessage());
        }
        if (withFailures) {
            String in = "";
            if (sourceFilter != null) {
                in = " AND p.name IN (" + String.join(",", java.util.Collections.nCopies(sourceFilter.size(), "?")) + ")";
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT p.name, n.path, pf.error FROM parsed_files pf JOIN nodes n ON n.id = pf.file_id"
                    + " JOIN projects p ON p.id = n.project_id WHERE pf.error IS NOT NULL" + in
                    + " ORDER BY p.name, n.path LIMIT " + MAX_FAILURES)) {
                int i = 1;
                if (sourceFilter != null) for (String name : sourceFilter) ps.setString(i++, name);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String msg = rs.getString(3);
                        if (msg.length() > MAX_MESSAGE) msg = msg.substring(0, MAX_MESSAGE) + "...";
                        failures.add(new Failure(rs.getString(1), rs.getString(2), msg.replace('\n', ' ')));
                    }
                }
            } catch (SQLException e) {
                return new Result(rows, failures, e.getMessage());
            }
        }
        return new Result(rows, failures, null);
    }
}
