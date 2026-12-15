// @file_purpose Implementation of command for hotword "status"
// @keywords status health doctor diagnose checks dashboard database schema Meilisearch sync auto-refresh schedule tables row counts node types index states
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import lynxindex.status.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
//--jtl--imports--end--*

public class StatusCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Scope the source list and sync comparison to one or a CSV subset of sources (omit = all)");
    private final BooleanArg details = new BooleanArg("details", false, false, "Also show SQLite version, source paths, node types and index states");
    private final BooleanArg tables = new BooleanArg("tables", false, false, "Also list every application table with its row count (capped, fast)");
    private final BooleanArg exact = new BooleanArg("exact", false, false, "With --tables: exact COUNT(*) per table instead of capped counts (slow on huge DBs)");
    private final BooleanArg json = new BooleanArg("json", false, false, "Print the facts as one JSON object instead of text (version, database, checks, config, sync, elements, auto-refresh; same exit code)");

    public StatusCommand() {
        super("status", "Single health/diagnostics command: environment checks (PASS/WARN/FAIL), database, sources, Meilisearch sync, auto-refresh; opt-in --details and --tables");
        args.addFlag(source);
        args.addFlag(details);
        args.addFlag(tables);
        args.addFlag(exact);
        args.addFlag(json);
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
        Connection conn = Database.getConnection();
        boolean wantDetails = Boolean.TRUE.equals(details.get());
        boolean wantTables = Boolean.TRUE.equals(tables.get());
        boolean wantExact = Boolean.TRUE.equals(exact.get());
        boolean failed = false;

        Set<String> filter = parseSourceFilter(source.get());

        // --- Collect (each section is independent and never throws) ---
        StatusDatabaseSection.Result db = StatusDatabaseSection.collect(conn, wantDetails, filter);
        int totalSources = db.totalSources();
        if (filter != null && db.error() == null) {
            for (String name : filter) {
                if (db.sources().stream().noneMatch(s -> s.name().equals(name))) {
                    console.printError("unknown source '" + name + "'");
                    cli.setExitCode(1);
                    return;
                }
            }
        }
        MeiliClient meili = MeiliClient.fromConfig(config);
        boolean reachable = meili.isReachable();
        StatusChecksSection.Result checks = StatusChecksSection.collect(conn, config, totalSources, meili, reachable);
        StatusSyncSection.Result sync = StatusSyncSection.collect(config, meili, reachable, db.sources());
        StatusAutoRefreshSection.Result auto = StatusAutoRefreshSection.collect(config, conn, nowSecondsSupplier.getAsLong());

        StatusConfigSection.Result configCheck = StatusConfigSection.collect(config);

        StatusElementsSection.Result elements = db.error() == null
            ? StatusElementsSection.collect(conn, wantDetails, filter) : null;

        if (Boolean.TRUE.equals(json.get())) {
            if (renderJson(cli, conn, db, checks, configCheck, sync, auto, elements, reachable, wantDetails, wantTables, wantExact)) {
                cli.setExitCode(1);
            }
            return;
        }

        // --- Render ---
        console.println("Database : " + db.path());
        if (db.error() != null) {
            console.printError("Database error: " + db.error());
            failed = true;
        } else {
            String schemaLine = "v" + db.schemaVersion();
            if (!db.schemaMatches()) schemaLine += " (expected v" + db.expectedSchemaVersion() + ")";
            console.println("Schema   : " + schemaLine);
            console.println("Sources  : " + db.totalSources());
        }

        renderChecks(console, checks);
        if (checks.fails() > 0) failed = true;
        renderConfig(console, configCheck);

        if (!renderSync(console, sync)) failed = true;
        if (reachable) renderMeiliSize(console, meili);
        if (elements != null) renderElements(console, elements, wantDetails);
        renderAutoRefresh(console, auto);
        if (wantDetails) renderDetails(console, db);
        if (wantTables) {
            try {
                renderTables(console, StatusTablesSection.collect(conn, wantExact), wantExact);
            } catch (SQLException e) {
                console.printError("Could not list tables: " + e.getMessage());
                failed = true;
            }
        }
        if (failed) cli.setExitCode(1);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Ticket 3320: the same facts as the text report, as one JSON line. Returns true when the report would fail (exit 1). */
    private static boolean renderJson(LynxIndexCLI cli, Connection conn, StatusDatabaseSection.Result db,
                                      StatusChecksSection.Result checks, StatusConfigSection.Result configCheck,
                                      StatusSyncSection.Result sync, StatusAutoRefreshSection.Result auto, StatusElementsSection.Result elements,
                                      boolean reachable, boolean wantDetails, boolean wantTables, boolean wantExact) {
        com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
        boolean failed = db.error() != null || checks.fails() > 0;
        ObjectNode out = m.createObjectNode();
        out.put("app_version", LynxIndexCLI.VERSION);
        ObjectNode d = out.putObject("database");
        d.put("path", db.path());
        d.put("schema_version", db.schemaVersion());
        d.put("expected_schema_version", db.expectedSchemaVersion());
        d.put("schema_matches", db.schemaMatches());
        if (db.error() != null) d.put("error", db.error());
        d.put("sources", db.totalSources());
        ObjectNode c = out.putObject("checks");
        c.put("summary", checks.summary());
        c.put("fails", checks.fails());
        ArrayNode ca = c.putArray("items");
        for (StatusChecksSection.Check k : checks.checks()) {
            ObjectNode o = ca.addObject();
            o.put("name", k.name());
            o.put("status", k.status());
            o.put("detail", k.detail());
        }
        ObjectNode cf = out.putObject("config");
        cf.put("ok", configCheck.ok());
        cf.put("keys", configCheck.keys());
        ArrayNode ci = cf.putArray("issues");
        for (ConfigSpec.Issue k : configCheck.issues()) {
            ObjectNode o = ci.addObject();
            o.put("key", k.key());
            if (k.value() != null) o.put("value", k.value());
            o.put("problem", k.problem());
            if (k.fallback() != null) o.put("fallback", k.fallback());
        }
        ObjectNode me = out.putObject("meilisearch");
        me.put("reachable", reachable);
        me.put("sync_state", sync.state().name().toLowerCase());
        if (sync.message() != null) me.put("message", sync.message());
        ArrayNode rows = me.putArray("sources");
        if (sync.rows() != null) {
            for (StatusSyncSection.Row r : sync.rows()) {
                ObjectNode o = rows.addObject();
                o.put("source", r.source());
                o.put("sqlite", r.sqlite());
                o.put("meili", r.meili());
                o.put("ok", r.ok());
            }
        }
        if (sync.state() == StatusSyncSection.State.MEILI_ERROR
            || (sync.state() == StatusSyncSection.State.COMPARED && !sync.allOk())) failed = true;
        me.put("in_sync", sync.state() == StatusSyncSection.State.COMPARED && sync.allOk());
        if (elements != null) {
            ObjectNode e = out.putObject("elements");
            if (elements.error() != null) e.put("error", elements.error());
            ArrayNode ea = e.putArray("sources");
            for (StatusElementsSection.Row r : elements.rows()) {
                ObjectNode o = ea.addObject();
                o.put("source", r.source());
                o.put("parsed_files", r.parsedFiles());
                o.put("failed_files", r.failedFiles());
                o.put("elements", r.elements());
            }
        }
        ObjectNode ar = out.putObject("auto_refresh");
        ar.put("enabled", auto.enabled());
        if (auto.error() != null) ar.put("error", auto.error());
        if (auto.note() != null) ar.put("note", auto.note());
        ArrayNode al = ar.putArray("lines");
        for (String line : auto.lines()) al.add(line);
        if (wantDetails && db.error() == null) {
            ObjectNode dd = out.putObject("details");
            dd.put("sqlite_version", db.sqliteVersion());
            dd.put("fts5", db.fts5());
            ArrayNode sa = dd.putArray("sources");
            for (Projects.SourceSummary s : db.sources()) {
                ObjectNode o = sa.addObject();
                o.put("name", s.name());
                o.put("path", s.path());
                o.put("files", s.fileCount());
                o.put("chunks", s.chunkCount());
                if (s.sourceRevision() != null && !s.sourceRevision().isEmpty()) o.put("revision", s.sourceRevision());
            }
            ObjectNode nt = dd.putObject("node_types");
            for (StatusDatabaseSection.Count k : db.nodeTypes()) nt.put(k.label(), k.count());
            ObjectNode is = dd.putObject("index_states");
            for (StatusDatabaseSection.Count k : db.indexStates()) is.put(k.label(), k.count());
        }
        if (wantTables) {
            try {
                StatusTablesSection.Result t = StatusTablesSection.collect(conn, wantExact);
                ObjectNode to = out.putObject("tables");
                to.put("exact", wantExact);
                ObjectNode counts = to.putObject("rows");
                for (StatusTablesSection.TableCount tc : t.tables()) counts.put(tc.name(), tc.display());
                to.put("total", (t.totalIsLowerBound() ? ">=" : "") + t.total());
            } catch (SQLException e) {
                out.put("tables_error", String.valueOf(e.getMessage()));
                failed = true;
            }
        }
        out.put("ok", !failed);
        cli.getConsole().println(out.toString());
        return failed;
    }

    /** CSV of source names to a set; null/blank means "all sources" (null). */
    private static Set<String> parseSourceFilter(String csv) {
        if (csv == null || csv.isBlank()) return null;
        Set<String> out = new LinkedHashSet<>();
        for (String part : csv.split(",")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out.isEmpty() ? null : out;
    }

    /**
     * Source of "now", in epoch seconds, for the auto-refresh "due in" column. Overridable
     * by tests (see {@link #setNowSecondsSupplier}), same pattern as {@code
     * AutoRefreshListCommand} (ticket #1594), so the reported "due in" is deterministic without a
     * real wait.
     */
    private LongSupplier nowSecondsSupplier = () -> System.currentTimeMillis() / 1000;

    /** Injects a fake clock; public so tests in the default package can reach it via {@code CommandRegistry.findCommand}. */
    public void setNowSecondsSupplier(LongSupplier nowSecondsSupplier) {
        this.nowSecondsSupplier = nowSecondsSupplier;
    }

    private static void renderChecks(ConsoleOutput console, StatusChecksSection.Result checks) {
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("CHECK",  20),
            new ConsoleOutput.TableColumn("STATUS",  6),
            new ConsoleOutput.TableColumn("DETAIL", 80)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (StatusChecksSection.Check c : checks.checks()) {
            rows.add(new ConsoleOutput.TableRow(List.of(c.name(), c.status(), c.detail())));
        }
        console.printTable(cols, rows, checks.summary());
    }

    /** Ticket 3330: the "config" section; a bad value is a warning (the default is used), never a failure. */
    private static void renderConfig(ConsoleOutput console, StatusConfigSection.Result res) {
        if (res.ok()) {
            console.println("Config   : " + res.keys() + " keys, all valid");
            return;
        }
        console.println("Config   : " + res.issues().size() + " problem(s)");
        for (ConfigSpec.Issue k : res.issues()) {
            console.printWarning("  " + k.describe());
        }
    }

    /** Renders the sync section; returns false if a source is out of sync or the sync state could not be read. */
    private static boolean renderSync(ConsoleOutput console, StatusSyncSection.Result sync) {
        switch (sync.state()) {
            case NO_SOURCES -> {
                console.println();
                console.printInfo("No sources indexed yet - run '" + PN.refresh + " --dir <path> --source <name>'.");
                return true;
            }
            case MEILI_UNREACHABLE -> {
                console.println();
                console.printWarning("Meilisearch unreachable - sync state unknown. Start it and re-run " + PN.status + ".");
                return true;
            }
            case MEILI_ERROR -> {
                console.printWarning("Could not read Meilisearch counts: " + sync.message());
                return false;
            }
            default -> { }
        }
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("SOURCE", 24),
            new ConsoleOutput.TableColumn("SQLITE", 10),
            new ConsoleOutput.TableColumn("MEILI",  10),
            new ConsoleOutput.TableColumn("SYNC",   10)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (StatusSyncSection.Row r : sync.rows()) {
            rows.add(new ConsoleOutput.TableRow(List.of(
                r.source(), String.valueOf(r.sqlite()), String.valueOf(r.meili()), r.ok() ? "ok" : "MISMATCH")));
        }
        boolean allOk = sync.allOk();
        console.printTable(cols, rows, allOk ? "All sources in sync" : "Some sources out of sync - run '" + PN.reindex + "' (or '" + PN.verify + " --fix')");
        return allOk;
    }

    /** Ticket 2790: file size vs used size of the Meilisearch database; the gap is what 'compact' reclaims. Never fails status. */
    private static void renderMeiliSize(ConsoleOutput console, MeiliClient meili) {
        try {
            MeiliClient.DiskSize d = meili.diskSize();
            long gap = Math.max(0, d.file() - d.used());
            String hint = gap * 10 > d.file() ? " - run '" + PN.compact + "' to reclaim" : "";
            console.println("Meilisearch size : instance-wide (all indexes + task queue): file " + MeiliCompaction.formatBytes(d.file())
                + ", used " + MeiliCompaction.formatBytes(d.used())
                + ", reclaimable " + MeiliCompaction.formatBytes(gap) + hint);
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            console.printWarning("Could not read Meilisearch size: " + e.getMessage());
        }
    }

    /** Per-source element stats (ticket 2403); with details also the failed files and their messages. */
    private static void renderElements(ConsoleOutput console, StatusElementsSection.Result res, boolean details) {
        if (res.error() != null) {
            console.printWarning("Could not read element stats: " + res.error());
            return;
        }
        if (res.rows().isEmpty()) return;
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("SOURCE", 24),
            new ConsoleOutput.TableColumn("PARSED", 10),
            new ConsoleOutput.TableColumn("FAILED", 10),
            new ConsoleOutput.TableColumn("ELEMENTS", 10)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (StatusElementsSection.Row r : res.rows()) {
            rows.add(new ConsoleOutput.TableRow(List.of(
                r.source(), String.valueOf(r.parsedFiles()), String.valueOf(r.failedFiles()), String.valueOf(r.elements()))));
        }
        console.printTable(cols, rows, "Element indexing (PARSED = files with a parsed_files row)");
        if (details && !res.failures().isEmpty()) {
            console.println("Failed element files (first " + res.failures().size() + "):");
            for (StatusElementsSection.Failure f : res.failures()) {
                console.println("  - " + f.path() + ": " + f.error());
            }
        }
    }

    private static void renderAutoRefresh(ConsoleOutput console, StatusAutoRefreshSection.Result auto) {
        console.println("Auto-refresh : " + (auto.enabled() ? "enabled" : "disabled") + " (this process)");
        if (auto.error() != null) console.printError(auto.error());
        if (auto.note() != null) console.printInfo(auto.note());
        for (String line : auto.lines()) console.println(line);
    }

    private static void renderDetails(ConsoleOutput console, StatusDatabaseSection.Result db) {
        if (db.error() != null) return;
        console.println();
        console.println("SQLite   : " + db.sqliteVersion() + " (FTS5 " + (db.fts5() ? "available" : "NOT available") + ")");
        console.println("Source details: (" + db.sources().size() + ")");
        for (Projects.SourceSummary s : db.sources()) {
            String rev = (s.sourceRevision() != null && !s.sourceRevision().isEmpty()) ? "  rev=" + s.sourceRevision() : "";
            console.println("  - " + s.name() + " (" + s.path() + ")  files=" + s.fileCount() + " chunks=" + s.chunkCount() + rev);
        }
        renderCounts(console, "Node types:", "nodes", db.nodeTypes());
        renderCounts(console, "Index states:", "nodes", db.indexStates());
    }

    private static void renderCounts(ConsoleOutput console, String title, String unit,
                                     List<StatusDatabaseSection.Count> counts) {
        console.println(title);
        if (counts.isEmpty()) console.println("  (none)");
        for (StatusDatabaseSection.Count c : counts) {
            console.println("  - " + c.label() + ": " + c.count() + " " + unit);
        }
    }

    private static void renderTables(ConsoleOutput console, StatusTablesSection.Result res, boolean exact) {
        console.println();
        if (res.tables().isEmpty()) {
            console.printInfo("No application tables found.");
            return;
        }
        console.println("Table row counts" + (exact ? " (exact):" : " (capped at "
            + StatusTablesSection.CAP + "; use --exact for real counts):"));
        for (StatusTablesSection.TableCount t : res.tables()) {
            console.println(String.format("%-32s %10s", t.name() + ":", t.display()));
        }
        console.println(String.format("%-32s %10s", "TOTAL:", (res.totalIsLowerBound() ? ">=" : "") + res.total()));
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "status";
    }

    @Override
    public String getGroup() {
        return "system";
    }

    @Override
    public String getGroupTitle() {
        return "System";
    }

}
