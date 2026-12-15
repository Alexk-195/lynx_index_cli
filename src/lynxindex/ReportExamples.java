// @file_purpose Built-in example reports (ticket 2830): fixed list of name, description, SQL and params, installed on request by report_examples through the same guard as report_add
// @keywords ReportExamples example reports largest_files files_per_extension skipped_files parse_errors source_overview element_kinds undocumented_elements longest_functions install seed
package lynxindex;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Example reports, written for the report views ({@code v_files}, {@code v_elements}; guide {@code docs/reports.md}).
 * They are installed by the {@code report_examples} command, never automatically, so a report the owner deleted
 * does not come back by itself. Each one is validated by {@link ReportSql} when installed, like any other report.
 */
public final class ReportExamples {

    public record Example(String name, String description, String sql, String params) { }

    public static final List<Example> ALL = List.of(
        new Example("largest_files", "Largest files of a source (size in bytes)",
            "SELECT path, size_bytes, ext FROM v_files "
            + "WHERE source = :source AND type = 'file' AND size_bytes IS NOT NULL "
            + "ORDER BY size_bytes DESC LIMIT 50", "source"),
        new Example("files_per_extension", "Number of files and total bytes per extension in a source",
            "SELECT coalesce(ext, '(none)') AS ext, count(*) AS files, sum(size_bytes) AS bytes FROM v_files "
            + "WHERE source = :source AND type <> 'dir' GROUP BY ext ORDER BY files DESC LIMIT 100", "source"),
        new Example("skipped_files", "Files kept by name only (binary or too large, no content indexed)",
            "SELECT path, skip_reason, size_bytes FROM v_files "
            + "WHERE source = :source AND state = 'skipped' ORDER BY size_bytes DESC LIMIT 200", "source"),
        new Example("parse_errors", "Files whose structural parse failed, with the parser and the error message",
            "SELECT path, parser, parse_error FROM v_files "
            + "WHERE source = :source AND parse_error IS NOT NULL ORDER BY path LIMIT 200", "source"),
        new Example("source_overview", "One row per source: files, folders, bytes, skipped files, parse errors, elements",
            "SELECT f.source, f.files, f.folders, f.bytes, f.skipped, f.parse_errors, "
            + "(SELECT count(*) FROM v_elements e WHERE e.source = :source) AS element_total "
            + "FROM (SELECT source, "
            + "sum(CASE WHEN type = 'dir' THEN 0 ELSE 1 END) AS files, "
            + "sum(CASE WHEN type = 'dir' THEN 1 ELSE 0 END) AS folders, "
            + "coalesce(sum(size_bytes), 0) AS bytes, "
            + "sum(CASE WHEN state = 'skipped' THEN 1 ELSE 0 END) AS skipped, "
            + "sum(CASE WHEN parse_error IS NOT NULL THEN 1 ELSE 0 END) AS parse_errors "
            + "FROM v_files WHERE source = :source) f", "source"),
        new Example("element_kinds", "Structural elements per language and kind in a source",
            "SELECT language, kind_name, count(*) AS n FROM v_elements "
            + "WHERE source = :source GROUP BY language, kind_name ORDER BY language, n DESC LIMIT 200", "source"),
        new Example("undocumented_elements", "Classes, interfaces, structs, enums, functions and methods without a doc comment, at least min_lines long (the index does not record visibility)",
            "SELECT path, kind_name, qualified_name, line_count FROM v_elements "
            + "WHERE source = :source AND has_doc = 0 AND kind IN ('cls', 'ifc', 'st', 'enm', 'fn', 'mth') "
            + "AND line_count >= :min_lines ORDER BY line_count DESC LIMIT 200", "source,min_lines:int"),
        new Example("longest_functions", "Longest functions, methods and constructors of a source (declaration line span)",
            "SELECT path, qualified_name, start_line, line_count FROM v_elements "
            + "WHERE source = :source AND kind IN ('fn', 'mth', 'ctor') ORDER BY line_count DESC LIMIT 50", "source"));

    private ReportExamples() { }

    /**
     * Validates (guard, read-only connection) the examples whose name is not taken yet and returns them, at most up to
     * {@link Reports#MAX_REPORTS}. An example that fails the guard throws {@link ReportSql.Rejected} (a bug, covered by a test).
     * Call outside a write transaction, then {@link #store} inside one.
     */
    public static List<Example> pending(Reports reports, String dbPath) throws SQLException, ReportSql.Rejected {
        List<Example> out = new ArrayList<>();
        int room = Reports.MAX_REPORTS - reports.count();
        for (Example e : ALL) {
            if (out.size() >= room) break;
            if (reports.findByIdOrName(e.name()) != null) continue;
            ReportSql.validate(dbPath, e.sql(), ReportSql.parseParams(e.params()));
            out.add(e);
        }
        return out;
    }

    /** Stores validated examples (an existing name is never overwritten: {@link #pending} skips taken names). */
    public static void store(Reports reports, List<Example> examples) throws SQLException, ReportSql.Rejected {
        for (Example e : examples) {
            reports.add(e.name(), e.description(), e.sql(), ReportSql.formatParams(ReportSql.parseParams(e.params())));
        }
    }
}
