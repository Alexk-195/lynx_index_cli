// @file_purpose Implementation of command for hotword "refresh_all"
// @keywords refresh batch iterate all sources update reconcile
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import lynxindex.refresh.MeiliGate;
import lynxindex.refresh.RefreshResult;
//--jtl--imports--end--*

public class RefreshAllCommand extends Command {

    // Argument declarations (generated) 
    private final IntegerArg max_file_kb = new IntegerArg("max_file_kb", false, null, "Skip files larger than this size in KB (0 = no limit). Remembered per source: omit it to reuse the source's stored limit (512 if none was ever given)");

    public RefreshAllCommand() {
        super("refresh_all", "Run refresh for every indexed source, reusing each source's stored directory path");
        args.addFlag(max_file_kb);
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
        Integer maxFileKbVal = this.max_file_kb.get();

        List<Projects.SourceSummary> sources;
        try {
            sources = Database.read(() -> new Projects(Database.getConnection()).listAllWithCounts());
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return;
        }

        if (sources.isEmpty()) {
            console.printInfo("No sources indexed — nothing to refresh.");
            return;
        }

        // Same reconciliation as 'refresh', once per source — dir is always read from the
        // database here since we're iterating already-indexed sources, not a fresh one.
        List<RefreshResult> results = new ArrayList<>();
        MeiliGate gate = new MeiliGate(); // probe Meili once per run
        for (Projects.SourceSummary s : sources) {
            // Ticket 1973: stop between sources, or inside one at refresh's own boundaries.
            try {
                CancelToken.current().throwIfCancelled("stopped before '" + s.name() + "'");
                console.println("== " + s.name() + " ==");
                results.add(RefreshCommand.refreshOneSource(cli, s.name(), null, maxFileKbVal, gate));
            } catch (CancelledException e) {
                if (!results.isEmpty()) printSummary(console, results);
                throw new CancelledException(e.getMessage() + "; " + results.size() + " of "
                    + sources.size() + " source(s) completed");
            }
        }

        printSummary(console, results);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Ticket 1975: each source runs refresh's chunked body. */
    @Override
    public boolean isChunked() { return true; }

    /** Ticket 1973: stops between sources or at refresh's boundaries inside one. */
    @Override
    public boolean isCancellable() { return true; }

    private static void printSummary(ConsoleOutput console, List<RefreshResult> results) {
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("SOURCE",  24),
            new ConsoleOutput.TableColumn("STATUS",   8),
            new ConsoleOutput.TableColumn("ADDED",    8),
            new ConsoleOutput.TableColumn("UPDATED",  8),
            new ConsoleOutput.TableColumn("REMOVED",  8),
            new ConsoleOutput.TableColumn("DETAIL",  50)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        int ok = 0, failed = 0;
        for (RefreshResult r : results) {
            if (r.ok()) ok++; else failed++;
            rows.add(new ConsoleOutput.TableRow(List.of(
                r.source(),
                r.ok() ? "ok" : "FAILED",
                String.valueOf(r.added()),
                String.valueOf(r.updated()),
                String.valueOf(r.removed()),
                r.ok() ? "-" : r.error())));
        }
        console.printTable(cols, rows,
            results.size() + " source(s) — " + ok + " ok, " + failed + " failed");
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "refresh_all";
    }

    @Override
    public String getGroup() {
        return "sources";
    }

    @Override
    public String getGroupTitle() {
        return "Sources";
    }

}
