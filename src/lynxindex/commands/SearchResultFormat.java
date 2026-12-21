// @file_purpose Result table of the search command (columns UID, FILE_UID, PATH, LINES, IN, SNIPPET, MATCHES)
// @keywords search result table print format file uid element label next footer
// Helper of SearchCommand (not a command); SearchCommand keeps thin delegates for its callers.

package lynxindex.commands;
import lynxindex.*;

import java.util.ArrayList;
import java.util.List;

/** Formatting of the hit table of {@link SearchCommand}. */
final class SearchResultFormat {
    private SearchResultFormat() {}

    static final String NEXT_FOOTER = "Next: " + PN.read_file_lines + "(uid=<UID>) or " + PN.read_file_lines + "(uid=<FILE_UID>, start_line=<a>, end_line=<b>) or " + PN.outline + "(uid=<FILE_UID>)";

    /**
     * Enclosing element per hit (ticket 2560): one query for the whole page ({@link HitElements}); a database
     * problem only drops the extra field, never the search result.
     */
    static java.util.Map<Long, String> elementLabels(List<MeiliClient.SearchHit> hits) {
        try {
            return Database.read(() -> HitElements.labels(Database.getConnection(), hits));
        } catch (java.sql.SQLException | RuntimeException e) {
            return java.util.Map.of();
        }
    }

    /**
     * Ticket 3030: {@code chunk id -> file UID (F-...)} of the hits, one query for the whole page; a database problem
     * only leaves the cells empty ("-"), never drops the search result.
     */
    static java.util.Map<Long, String> fileUids(List<MeiliClient.SearchHit> hits) {
        try {
            return Database.read(() -> {
                java.util.Map<Long, Long> ids = new Chunks(Database.getConnection()).fileIdsOf(
                    hits.stream().map(MeiliClient.SearchHit::id).collect(java.util.stream.Collectors.toSet()));
                java.util.Map<Long, String> out = new java.util.HashMap<>();
                ids.forEach((chunk, file) -> out.put(chunk, Uid.format(Uid.Kind.FILE, file)));
                return out;
            });
        } catch (java.sql.SQLException | RuntimeException e) {
            return java.util.Map.of();
        }
    }

    /**
     * As above with the file UIDs ({@code chunk id -> F-...}, ticket 3030): column UID stays the chunk UID (C-...),
     * FILE_UID right after it is the UID of the chunk's file (F-..., the one find_files prints); no entry shows "-".
     */
    static void printResults(ConsoleOutput console, List<MeiliClient.SearchHit> hits, boolean collapsed,
            String fileFooter, java.util.Map<Long, String> elements, java.util.Map<Long, String> fileUids, String facetLine,
            SearchCommand.FileTotal more) {
        boolean withElements = elements != null && !elements.isEmpty();
        List<ConsoleOutput.TableColumn> cols = new ArrayList<>(List.of(
            new ConsoleOutput.TableColumn("UID", 14),
            new ConsoleOutput.TableColumn("FILE_UID", 14),
            new ConsoleOutput.TableColumn("PATH",     120),
            new ConsoleOutput.TableColumn("LINES",    12)));
        if (withElements) cols.add(new ConsoleOutput.TableColumn("IN", 4 + HitElements.MAX_NAME_CHARS + 3));
        cols.add(new ConsoleOutput.TableColumn("SNIPPET",  250));
        cols.add(new ConsoleOutput.TableColumn("MATCHES",  7));
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (MeiliClient.SearchHit h : hits) {
            List<String> cells = new ArrayList<>(List.of(
                Uid.format(Uid.Kind.CHUNK, h.id()),
                fileUids.getOrDefault(h.id(), "-"),
                h.path(),
                h.startLine() + "-" + h.endLine()));
            if (withElements) cells.add(elements.getOrDefault(h.id(), ""));
            cells.add(h.snippet() == null ? "" : h.snippet());
            cells.add(collapsed ? String.valueOf(h.matchedChunks()) : "1");
            rows.add(new ConsoleOutput.TableRow(cells));
        }
        console.printTable(cols, rows, (more == null ? hits.size() + " result(s)" : more.text(hits.size()))
            + (collapsed ? " (MATCHES = matched chunks in fetched window)" : "")
            + (fileFooter == null ? "" : "\n" + fileFooter)
            + (facetLine == null ? "" : "\n" + facetLine)
            + "\n" + NEXT_FOOTER);
    }
}
