// @file_purpose Implementation of command for hotword "find_files"
// @keywords find filename substring wildcard glob search trigram FTS5 paths
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
//--jtl--imports--end--*

public class FindFilesCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg name = new StringArg("name", true, null, "Filename substring, or glob with * (any run of characters) and ? (one character), case-insensitive; a glob matches the whole filename (whole path if it contains '/')");
    private final StringArg source = new StringArg("source", false, null, "Limit results to this source/project — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]; unknown names are an error");
    private final IntegerArg limit = new IntegerArg("limit", false, 20, "Maximum number of results (default 20, 1 to 1000); ignored with count");
    private final BooleanArg count = new BooleanArg("count", false, false, "Return only the number of matching files per source plus a total (no paths); limit is ignored");
    private final BooleanArg detailed = new BooleanArg("detailed", false, false, "Add columns SIZE (stored bytes) and HASH (stored CRC32, 8 hex digits; - for a skipped file); ignored with count");

    public FindFilesCommand() {
        super("search_by_filename", "Filename search (substring or * ? wildcards); returns file UIDs (F-...) and project-prefixed paths (e.g. linux/fs/read_file.c) — use the UID or the path directly in read_file_lines or list_folder");
        args.setTextArgument(name);
        args.addFlag(source);
        args.addFlag(limit);
        args.addFlag(count);
        args.addFlag(detailed);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        ConsoleOutput console = cli.getConsole();
        String nameStr = normalizeName(this.name.get());
        String sourceName = this.source.get();
        int limitVal = this.limit.get() != null ? this.limit.get() : 20;
        boolean countMode = Boolean.TRUE.equals(this.count.get());

        if (nameStr.isEmpty()) {
            console.printError("name must not be empty (use \"*\" to match every file)");
            return;
        }
        if (!countMode && (limitVal < 1 || limitVal > MAX_LIMIT)) {
            console.printError("limit must be between 1 and " + MAX_LIMIT + " (use count=true for totals)");
            return;
        }

        NodesFts nodesFts = new NodesFts(Database.getConnection());

        List<NodesFts.Entry> results;
        try {
            String srcErr = Projects.checkSources(sourceName);
            if (srcErr != null) { console.printError(srcErr); return; }
            if (countMode) {
                printCounts(console, nameStr, nodesFts.countBySource(nameStr, sourceName));
                return;
            }
            // one extra row tells whether the limit cut the result
            results = nodesFts.search(nameStr, sourceName, limitVal + 1);
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return;
        }

        if (results.isEmpty()) {
            console.printInfo("No files matching: " + nameStr);
            return;
        }

        boolean more = results.size() > limitVal;
        if (more) results = results.subList(0, limitVal);
        printResults(console, results, Boolean.TRUE.equals(this.detailed.get()), more);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Upper bound for --limit; larger listings belong to count=true or db_query. */
    static final int MAX_LIMIT = 1000;

    /**
     * Trims the name and turns Windows separators into '/', the separator of every stored
     * path (DiskScanner and index_file store paths with '/'). Null becomes "".
     */
    static String normalizeName(String raw) {
        return raw == null ? "" : raw.trim().replace('\\', '/');
    }

    private static void printCounts(ConsoleOutput console, String name, java.util.Map<String, Long> counts) {
        if (counts.isEmpty()) {
            console.printInfo("No files matching: " + name);
            return;
        }
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("SOURCE",  30),
            new ConsoleOutput.TableColumn("MATCHES", 12)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        long total = 0;
        for (java.util.Map.Entry<String, Long> e : counts.entrySet()) {
            rows.add(new ConsoleOutput.TableRow(List.of(e.getKey(), String.valueOf(e.getValue()))));
            total += e.getValue();
        }
        console.printTable(cols, rows, total + " match(es) in " + counts.size() + " source(s)");
    }

    private static void printResults(ConsoleOutput console, List<NodesFts.Entry> results, boolean detailed,
                                     boolean more) {
        List<ConsoleOutput.TableColumn> cols = new ArrayList<>(List.of(
            new ConsoleOutput.TableColumn("UID",      14),
            new ConsoleOutput.TableColumn("FILENAME", 30),
            new ConsoleOutput.TableColumn("PATH",     80)
        ));
        if (detailed) {
            // ticket 2840: stored size and hash as own columns (SIZE as in recent)
            cols.add(new ConsoleOutput.TableColumn("SIZE", 12));
            cols.add(new ConsoleOutput.TableColumn("HASH", 8));
        }
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        int skipped = 0;
        for (NodesFts.Entry e : results) {
            String path = e.skipReason() == null ? e.path()
                : e.path() + "  [skipped: " + e.skipReason() + "]";
            List<String> row = new ArrayList<>(List.of(Uid.format(Uid.Kind.FILE, e.nodeId()), e.filename(), path));
            if (detailed) {
                row.add(e.sizeBytes() == null ? "-" : e.sizeBytes() + "B");
                row.add(e.hash() == null ? "-" : String.format("%08x", e.hash())); // 8 digits, as duplicates
            }
            rows.add(new ConsoleOutput.TableRow(row));
            skipped += e.skipReason() == null ? 0 : 1;
        }
        String footer = results.size() + " result(s)";
        if (skipped > 0) {
            footer += ", " + skipped + " skipped (found by name only; " + PN.search + " and " + PN.grep + " do not see their content)";
        }
        if (more) {
            footer += "; limit " + results.size() + " hit, more files match"
                + " (count=true for totals; narrow with source or a tighter pattern)";
        }
        console.printTable(cols, rows, footer);
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "find_files";
    }

    @Override
    public String getGroup() {
        return "search";
    }

    @Override
    public String getGroupTitle() {
        return "Search";
    }

}
