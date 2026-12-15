// @file_purpose Implementation of command for hotword "verify"
// @keywords verify Meilisearch SQLite sync count mismatch reindex
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
//--jtl--imports--end--*

public class VerifyCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Scope to one or a CSV subset of sources (omit = all sources)");
    private final BooleanArg wait = new BooleanArg("wait", false, true, "Drain the Meili task queue first (default true); false = immediate snapshot");
    private final IntegerArg timeout = new IntegerArg("timeout", false, 600, "Timeout in seconds for queue draining (default 600; 0 = infinite)");
    private final BooleanArg fix = new BooleanArg("fix", false, false, "After reporting, reindex mismatched sources and re-verify (default false)");

    public VerifyCommand() {
        super("index_verify", "Confirm Meilisearch doc count matches SQLite chunk count per source");
        args.addFlag(source);
        args.addFlag(wait);
        args.addFlag(timeout);
        args.addFlag(fix);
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
        LynxIndexConfiguration config = cli.getConfig();

        String sourceName = this.source.get();
        boolean doWait    = !Boolean.FALSE.equals(this.wait.get());
        int timeoutSecs   = this.timeout.get() != null ? this.timeout.get() : 600;
        boolean doFix     = Boolean.TRUE.equals(this.fix.get());

        MeiliClient meili = MeiliClient.fromConfig(config);
        if (!meili.isReachable()) {
            console.printError("Meilisearch is not reachable at " + config.meili_host
                + ". Start Meilisearch and retry.");
            cli.setExitCode(1);
            return;
        }

        String indexName = config.meili_index_name;

        // --- Step 1: collect SQLite chunk counts ---
        Map<String, Long> sqliteCounts;
        try {
            sqliteCounts = Database.read(() -> buildSqliteCounts(sourceName));
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            cli.setExitCode(1);
            return;
        }

        if (sqliteCounts.isEmpty()) {
            console.printInfo("No sources found in SQLite" +
                (sourceName != null && !sourceName.isBlank() ? " for --source " + sourceName : "") + ".");
            return;
        }

        // Ticket 1973: verify only reads until --fix, so every step below may stop it.
        final CancelToken cancel = CancelToken.current();
        final String readOnly = "stopped before the comparison finished; verify changes nothing";
        cancel.throwIfCancelled(readOnly);

        // A background auto-refresh (in the MCP server process) may be mid-run: say so up
        // front — the drain below can block on its push, and its counts are still moving.
        Map<String, String> refreshing = loadRefreshProgress(sqliteCounts.keySet());
        if (!refreshing.isEmpty()) {
            console.println("Auto-refresh in progress:");
            for (Map.Entry<String, String> e : refreshing.entrySet()) {
                console.println("  " + e.getKey() + ": " + e.getValue());
            }
        }

        if (!drainQueue(cli, meili, indexName, doWait, timeoutSecs)) return;

        Map<String, Long> meiliCounts = fetchMeiliCounts(cli, meili, indexName);
        if (meiliCounts == null) return;
        crossCheckTotal(console, meili, indexName, meiliCounts);

        cancel.throwIfCancelled(readOnly);

        // --- Step 4: compute and print results ---
        List<VerifyScorer.SourceResult> results = VerifyScorer.compare(sqliteCounts, meiliCounts);
        printTable(console, results, loadRefreshProgress(sqliteCounts.keySet()));

        boolean hasMismatches = !VerifyScorer.allOk(results);

        if (doFix && hasMismatches) {
            results = fixMismatches(cli, meili, indexName, timeoutSecs, sqliteCounts, results);
            if (results == null) return;
            hasMismatches = !VerifyScorer.allOk(results);
        }

        if (hasMismatches) {
            console.println("\nResult: FAIL — " + VerifyScorer.mismatches(results).size()
                + " source(s) have mismatched counts.");
            cli.setExitCode(1);
        } else {
            console.println("\nResult: OK — all sources match.");
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Step 2: optionally drain the task queue; false after the failure was reported. */
    private static boolean drainQueue(LynxIndexCLI cli, MeiliClient meili, String indexName,
                                      boolean doWait, int timeoutSecs) {
        ConsoleOutput console = cli.getConsole();
        if (doWait) {
            long timeoutMs = timeoutSecs == 0 ? 0L : (long) timeoutSecs * 1000L;
            console.println("Draining Meilisearch task queue for index '" + indexName + "'...");
            try {
                meili.drainTaskQueue(indexName, timeoutMs); // polls the cancel token
                console.println("Queue drained — taking count snapshot.");
            } catch (IOException e) {
                console.printError("Queue drain failed: " + e.getMessage());
                cli.setExitCode(1);
                return false;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                console.printError("Interrupted while draining queue.");
                cli.setExitCode(1);
                return false;
            }
        } else {
            console.println("--wait false — taking immediate count snapshot (queue may be in flight).");
        }
        return true;
    }

    /** Step 3: the Meilisearch counts per source; null after the failure was reported. */
    private static Map<String, Long> fetchMeiliCounts(LynxIndexCLI cli, MeiliClient meili, String indexName) {
        ConsoleOutput console = cli.getConsole();
        Map<String, Long> meiliCounts;
        try {
            meiliCounts = meili.facetCountsBySource(indexName);
        } catch (IOException e) {
            console.printError("Failed to fetch Meili counts: " + e.getMessage());
            cli.setExitCode(1);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Interrupted fetching Meili counts.");
            cli.setExitCode(1);
            return null;
        }
        return meiliCounts;
    }

    /** Warn when the facet sum differs from the index's document count. */
    private static void crossCheckTotal(ConsoleOutput console, MeiliClient meili, String indexName,
                                        Map<String, Long> meiliCounts) {
        try {
            long totalMeili = meili.countDocuments(indexName);
            long totalFacet = meiliCounts.values().stream().mapToLong(Long::longValue).sum();
            if (totalFacet != totalMeili) {
                console.println("Warning: facet sum (" + totalFacet + ") != /stats numberOfDocuments ("
                    + totalMeili + ") — index may have unlabelled docs.");
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            console.println("Warning: could not cross-check grand total: " + e.getMessage());
        }
    }

    /**
     * Step 5: reindex the mismatched sources, wait for the queue and compare again; the new results,
     * or null after the failure was reported.
     */
    private static List<VerifyScorer.SourceResult> fixMismatches(LynxIndexCLI cli, MeiliClient meili, String indexName,
            int timeoutSecs, Map<String, Long> sqliteCounts, List<VerifyScorer.SourceResult> results) {
        ConsoleOutput console = cli.getConsole();
        final CancelToken cancel = CancelToken.current();
        List<String> toFix = VerifyScorer.mismatches(results).stream()
            .map(VerifyScorer.SourceResult::source).toList();
        console.println("\nFixing " + toFix.size() + " mismatched source(s) via " + PN.reindex + "...");
        int fixed = 0;
        for (String src : toFix) {
            // Between sources only: reindex itself is not cancellable (it deletes a source's
            // documents before pushing them again), so each source is rebuilt completely.
            cancel.throwIfCancelled("stopped after reindexing " + fixed + " of " + toFix.size()
                + " mismatched source(s); run " + PN.verify + " --fix again for the rest");
            console.println("  Reindexing: " + src);
            cli.dispatch(console, PN.reindex + " --source " + src);
            fixed++;
        }

        // Re-fetch and re-verify
        console.println("\nRe-verifying after fix...");
        Map<String, Long> meiliCountsAfter;
        try {
            meili.drainTaskQueue(indexName, timeoutSecs == 0 ? 0L : (long) timeoutSecs * 1000L);
            meiliCountsAfter = meili.facetCountsBySource(indexName);
        } catch (IOException e) {
            console.printError("Failed to re-verify: " + e.getMessage());
            cli.setExitCode(1);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Interrupted during re-verify.");
            cli.setExitCode(1);
            return null;
        }
        results = VerifyScorer.compare(sqliteCounts, meiliCountsAfter);
        printTable(console, results, loadRefreshProgress(sqliteCounts.keySet()));
        return results;
    }

    /**
     * Ticket 1975: the SQLite counts are short read units; the Meilisearch drain (up to
     * --timeout) and the facet fetch hold no gate, so MCP reads and writers both proceed.
     */
    @Override
    public boolean isChunked() { return true; }

    /**
     * Ticket 1973: cancellable at every step (it only reads), the queue drain included; with
     * --fix only between two reindexed sources.
     */
    @Override
    public boolean isCancellable() { return true; }

    /**
     * Builds a map of source name → SQLite chunk count.
     * If {@code sourceName} is non-blank, scopes to that source (may be CSV).
     */
    private static Map<String, Long> buildSqliteCounts(String sourceName) throws SQLException {
        Projects projects = new Projects(Database.getConnection());
        List<Projects.SourceSummary> all = projects.listAllWithCounts();

        List<String> filter = SearchCommand.parseSources(sourceName);
        Map<String, Long> result = new LinkedHashMap<>();
        for (Projects.SourceSummary s : all) {
            if (filter.isEmpty() || filter.contains(s.name())) {
                result.put(s.name(), s.chunkCount());
            }
        }
        return result;
    }

    /**
     * Live progress of background auto-refresh runs, per source in {@code sources}: the
     * auto_refresh rows' progress (see {@link AutoRefreshListCommand#formatProgress}), several
     * rows of one source joined with "; ". Sources with no run in flight are absent. Best-effort:
     * a database error yields an empty map rather than failing verify.
     */
    private static Map<String, String> loadRefreshProgress(java.util.Set<String> sources) {
        Map<String, String> result = new LinkedHashMap<>();
        long now = System.currentTimeMillis() / 1000L;
        Database.acquireRead();
        try {
            Projects projects = new Projects(Database.getConnection());
            for (AutoRefresh.Entry row : new AutoRefresh(Database.getConnection()).list()) {
                if (row.progress() == null) continue;
                Projects.Entry proj = projects.findById(row.sourceId());
                if (proj == null || !sources.contains(proj.name())) continue;
                String where = row.folder() == null ? "" : "[" + row.folder() + "] ";
                result.merge(proj.name(), where + AutoRefreshListCommand.formatProgress(row, now),
                    (a, b) -> a + "; " + b);
            }
        } catch (SQLException e) {
            // progress is informational only
        } finally {
            Database.releaseRead();
        }
        return result;
    }

    private static void printTable(ConsoleOutput console, List<VerifyScorer.SourceResult> results,
                                   Map<String, String> refreshing) {
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("SOURCE",  24),
            new ConsoleOutput.TableColumn("SQLITE",  10),
            new ConsoleOutput.TableColumn("MEILI",   10),
            new ConsoleOutput.TableColumn("STATUS",  20),
            new ConsoleOutput.TableColumn("REFRESH", 48)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (VerifyScorer.SourceResult r : results) {
            rows.add(new ConsoleOutput.TableRow(List.of(
                r.source(),
                String.valueOf(r.sqliteCount()),
                String.valueOf(r.meiliCount()),
                r.statusLabel(),
                refreshing.getOrDefault(r.source(), "-")
            )));
        }
        int mismatchCount = (int) results.stream().filter(r -> !r.ok()).count();
        String footer = results.size() + " source(s)";
        if (mismatchCount > 0) footer += ", " + mismatchCount + " MISMATCH(ES)";
        console.printTable(cols, rows, footer);
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "verify";
    }

    @Override
    public String getGroup() {
        return "index";
    }

    @Override
    public String getGroupTitle() {
        return "Index";
    }

}
