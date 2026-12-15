// @file_purpose Implementation of command for hotword "grep"
// @keywords grep search regex literal exact symbols tokens multi-line needle count profile non-UTF-8 byte-exact
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.PatternSyntaxException;
//--jtl--imports--end--*

public class GrepCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg pattern = new StringArg("pattern", true, null, "Regular expression (or literal substring with --fixed, which may contain newlines) to match against each line");
    private final StringArg source = new StringArg("source", false, null, "Limit to this source/project — single \"linux\", comma-separated \"linux,myrepo\", or JSON array");
    private final BooleanArg fixed = new BooleanArg("fixed", false, false, "Treat pattern as a literal substring instead of a regex (may span lines unless --ignore_case)");
    private final BooleanArg ignore_case = new BooleanArg("ignore_case", false, false, "Case-insensitive matching");
    private final IntegerArg limit = new IntegerArg("limit", false, 50, "Maximum number of matching lines to return (default 50)");
    private final StringArg ext = new StringArg("ext", false, null, "Filter by file extension (e.g. .c or .py)");
    private final BooleanArg non_utf8 = new BooleanArg("non_utf8", false, false, "Also search files that are not valid UTF-8 (default false: skipped and counted)");
    private final BooleanArg count = new BooleanArg("count", false, false, "Only print per-source and total matching-line counts, no lines (ignores --limit)");
    private final BooleanArg index = new BooleanArg("index", false, true, "Use the trigram index to pick candidate files (default true); false scans every file on disk, which also finds text in files changed since the last refresh");
    private final BooleanArg profile = new BooleanArg("profile", false, false, "Print the profiling block after the results (default false)");

    public GrepCommand() {
        super("search_regex", "Exact/regex text search, like grep, over indexed file content; returns UID (file, F-...), path, line and text matches (multi-line --fixed needles, --count, profile) — the complement to ranked fuzzy search");
        args.setTextArgument(pattern);
        args.addFlag(source);
        args.addFlag(fixed);
        args.addFlag(ignore_case);
        args.addFlag(limit);
        args.addFlag(ext);
        args.addFlag(non_utf8);
        args.addFlag(count);
        args.addFlag(index);
        args.addFlag(profile);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        long cmdStart = System.nanoTime();
        ConsoleOutput console = cli.getConsole();
        String patternStr = this.pattern.get();
        String sourceName = this.source.get();
        boolean fixedVal = Boolean.TRUE.equals(this.fixed.get());
        boolean ignoreCase = Boolean.TRUE.equals(this.ignore_case.get());
        boolean countOnly = Boolean.TRUE.equals(this.count.get());
        boolean nonUtf8 = Boolean.TRUE.equals(this.non_utf8.get());
        boolean mcp = cli.isMcpRequest();
        // Tickets 2300/2960: the profiling block is opt-in (default false) on the CLI and over MCP.
        boolean showProfile = Boolean.TRUE.equals(this.profile.get());
        int limitVal = this.limit.get() != null ? this.limit.get() : 50;

        // Compile the matcher (regex by default; literal substring with --fixed)
        GrepQuery query;
        try {
            query = GrepScanner.compile(patternStr, fixedVal, ignoreCase);
        } catch (PatternSyntaxException e) {
            console.printError("Invalid regex: " + e.getMessage() + " (use --fixed for literal matching)");
            return;
        } catch (IllegalArgumentException e) {
            console.printError(e.getMessage());
            return;
        }
        if (!fixedVal && GrepScanner.regexNeedsNewline(patternStr)) {
            console.printWarning("A regex is matched per line, so an explicit \\n in it never matches; "
                + "use --fixed for a multi-line needle.");
        }

        try {
            Projects projects = new Projects(Database.getConnection());
            Nodes nodes = new Nodes(Database.getConnection());

            List<Projects.Entry> targets = NodeItemIterator.resolveTargets(
                projects, SearchCommand.parseSources(sourceName), console);

            int threads = Integer.getInteger("lynx.grep.threads",
                Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors())));
            GrepScanner.Options options = new GrepScanner.Options(nonUtf8, countOnly, limitVal);
            long maxSeconds = mcp ? mcpMaxSeconds(cli) : 0;
            options.maxSeconds(maxSeconds);
            GrepScanner.Result res;
            long listingNanos;
            // Ticket 3024: index=true (default) lets a source with a complete grep index list only the files that can contain the literal.
            boolean useIndex = !Boolean.FALSE.equals(this.index.get());
            GrepItemSource items = new GrepItemSource(nodes, new GrepPending(Database.getConnection()), targets,
                this.ext.get(), query, useIndex);
            try (items) {
                res = GrepScanner.scan(query, options, items, threads,
                    (files, found) -> console.printStatus("grep: " + files + " files scanned, "
                        + found + " match(es) so far..."),
                    Long.getLong("lynx.grep.progress_ms", 3000L), () -> items.handedOut);
                listingNanos = items.listingNanos;
                if (items.failure != null) throw items.failure;
            }
            res.profile().listingNanos = listingNanos;
            if (res.profile().timedOut) {
                console.printWarning(PN.grep + " stopped after " + maxSeconds + " s (mcp_http.grep_max_seconds): partial result, "
                    + res.profile().filesOpened + " file(s) scanned. Narrow with source=, a more specific pattern or fixed=true.");
            }
            long outStart = System.nanoTime();
            printResults(console, nodes, res, countOnly, patternStr, limitVal);
            long outNanos = System.nanoTime() - outStart;
            if (showProfile) printProfile(console, res.profile(), items, useIndex, outNanos, System.nanoTime() - cmdStart);
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*

    /** Ticket 1973: grep only reads, so it stops at the next file when its request is cancelled. */
    @Override
    public boolean isCancellable() { return true; }

    /** Wall-time bound for MCP calls from {@code mcp_http_grep_max_seconds}; 0 = unbounded, a bad value uses the default 60. */
    private static long mcpMaxSeconds(LynxIndexCLI cli) {
        return cli.getConfig().get_mcp_http_grep_max_seconds();
    }

    private static void printResults(ConsoleOutput console, Nodes nodes, GrepScanner.Result res,
                                     boolean countOnly, String pattern, int limit) throws SQLException {
        if (countOnly) {
            List<ConsoleOutput.TableColumn> cols = List.of(
                new ConsoleOutput.TableColumn("SOURCE", 30),
                new ConsoleOutput.TableColumn("MATCHING LINES", 16));
            List<ConsoleOutput.TableRow> rows = new ArrayList<>();
            for (Map.Entry<String, Long> e : res.perSource().entrySet()) {
                rows.add(new ConsoleOutput.TableRow(List.of(e.getKey(), String.valueOf(e.getValue()))));
            }
            console.printTable(cols, rows, res.totalLines() + " matching line(s) in "
                + res.profile().filesWithHits + " file(s)");
            return;
        }
        if (res.matches().isEmpty()) {
            console.printInfo("No matches for: " + pattern.replace("\n", "\\n")
                + " (" + res.profile().filesOpened + " file(s) scanned)");
            return;
        }
        // Ticket 3030: leading file UID column as in find_files; one batched lookup over the distinct files with a hit
        // (never one query per row), the same for index=true and index=false because it only reads nodes.
        Map<String, Long> ids = nodes.idsByPath(res.matches().stream().map(GrepScanner.Match::path).collect(java.util.stream.Collectors.toSet()));
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("UID", 14),
            new ConsoleOutput.TableColumn("PATH", 60),
            new ConsoleOutput.TableColumn("LINE", 8),
            new ConsoleOutput.TableColumn("MATCH", 100)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (GrepScanner.Match m : res.matches()) {
            String text = m.text().strip();
            if (text.length() > 200) text = text.substring(0, 197) + "...";
            Long id = ids.get(m.path());
            rows.add(new ConsoleOutput.TableRow(List.of(
                id == null ? "-" : Uid.format(Uid.Kind.FILE, id), m.path(), String.valueOf(m.line()), text)));
        }
        String summary = res.matches().size() + " match(es)"
            + (res.truncated() ? " (stopped at --limit " + limit + "; narrow with --source or a tighter pattern)" : "");
        console.printTable(cols, rows, summary);
    }

    private static String sec(long nanos) {
        return String.format(Locale.ROOT, "%.3f s", nanos / 1e9);
    }

    /** Plain-text profile block (paste-friendly). Times of read/search/lookup/utf8 are CPU-seconds summed over threads. */
    private static void printProfile(ConsoleOutput console, GrepScanner.Profile p, GrepItemSource src, boolean useIndex,
                                    long outNanos, long totalNanos) {
        double wall = Math.max(1e-9, p.wallNanos / 1e9);
        long cpu = p.readNanos + p.searchNanos + p.lineNanos + p.utf8Nanos;
        console.println();
        console.println("Profile (grep)");
        console.println("  wall total (command)       " + sec(totalNanos));
        console.println("  wall scan                  " + sec(p.wallNanos));
        console.println("  node listing / cursor      " + sec(p.listingNanos) + "  (consumer thread, SQL)");
        printIndexProfile(console, src, useIndex);
        console.println("  open + read                " + sec(p.readNanos) + " CPU");
        console.println("  search                     " + sec(p.searchNanos) + " CPU");
        console.println("  line / text lookup         " + sec(p.lineNanos) + " CPU  (sampled estimate, whole-buffer path only)");
        console.println("  UTF-8 check / decode       " + sec(p.utf8Nanos) + " CPU");
        console.println("  output                     " + sec(outNanos));
        console.println("  worker CPU sum             " + sec(cpu) + "  (" + String.format(Locale.ROOT, "%.1f", cpu / 1e9 / wall) + " x wall)");
        console.println("  files listed / opened      " + p.filesListed + " / " + p.filesOpened);
        console.println("  skipped: unreadable/missing " + p.filesSkippedUnreadable
            + ", non-UTF-8 with hit " + p.filesSkippedNonUtf8);
        console.println("  binary (NUL in 8 KB)       " + p.filesBinary + " (searched)");
        console.println("  non-UTF-8 included         " + p.filesIncludedNonUtf8);
        console.println("  files with hits            " + p.filesWithHits);
        console.println("  bytes read                 " + p.bytesRead + " (" + p.bytesRead / (1024 * 1024) + " MB)");
        console.println("  throughput (wall)          " + String.format(Locale.ROOT, "%.0f MB/s, %.0f files/s",
            p.bytesRead / 1048576.0 / wall, p.filesOpened / wall));
        console.println("  threads                    " + p.threads);
        console.println("  largest file               " + p.largestFile + " bytes; streamed files: " + p.filesStreamed);
        console.println("  early stop at limit        " + (p.earlyStop ? "yes, after " + p.earlyStopAfterFiles + " file(s)" : "no"));
        console.println("  peak heap (pools, sum)     " + p.peakHeapBytes / (1024 * 1024) + " MB");
    }

    /** Ticket 3024: per source whether the index picked the files (or why not), grams and posting lists read, candidates, pending files, lookup time. */
    private static void printIndexProfile(ConsoleOutput console, GrepItemSource src, boolean useIndex) {
        if (!useIndex) {
            console.println("  index                      off (index=false): every file on disk is scanned");
            return;
        }
        long lists = 0, cand = 0, pend = 0;
        for (GrepItemSource.Note n : src.notes()) {
            console.println("  index " + String.format("%-22s", n.source) + (n.used()
                ? "yes (" + n.segments + " segment(s), " + n.candidates + " candidate(s), " + n.pending + " pending file(s))"
                : "no: " + n.reason));
            lists += n.listsRead; cand += n.candidates; pend += n.pending;
        }
        if (src.unreached() > 0) console.println("  index                      " + src.unreached() + " source(s) not reached (scan stopped early)");
        console.println("  index grams / lists read   " + src.grams() + " / " + lists);
        console.println("  index candidates / pending " + cand + " / " + pend);
        console.println("  index lookup time          " + sec(src.indexNanos));
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "grep";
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
