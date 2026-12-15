// @file_purpose Implementation of command for hotword "auto_refresh_list"
// @keywords auto_refresh list schedule cron next rows status due enabled operator
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
//--jtl--imports--end--*

public class AutoRefreshListCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Limit the listing to schedule rows for this source/project");

    public AutoRefreshListCommand() {
        super("auto_refresh_list", "List auto-refresh schedule rows: id, source, folder, schedule (interval or cron), enabled, update type, last run, last status, due in, live progress");
        args.addFlag(source);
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
        String sourceFilter = this.source.get();

        Projects projects = new Projects(Database.getConnection());
        AutoRefresh autoRefresh = new AutoRefresh(Database.getConnection());
        try {
            List<AutoRefresh.Entry> rows;
            if (sourceFilter != null && !sourceFilter.isBlank()) {
                Projects.Entry proj = projects.findByName(sourceFilter);
                if (proj == null) {
                    console.printError("Source '" + sourceFilter + "' not found. See " + PN.list_sources + ".");
                    cli.setExitCode(1);
                    return;
                }
                rows = autoRefresh.listBySource(proj.id());
            } else {
                rows = autoRefresh.list();
            }

            if (rows.isEmpty()) {
                console.printInfo("No auto_refresh schedule rows.");
                return;
            }

            printRows(console, projects, rows);
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            cli.setExitCode(1);
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /**
     * Source of "now", in epoch seconds, for the "due in" column. Overridable by tests (see
     * {@link #setNowSecondsSupplier}) so due-in output is deterministic without a real wait —
     * the ticket's "computed from an injectable clock" requirement.
     */
    private LongSupplier nowSecondsSupplier = () -> System.currentTimeMillis() / 1000;

    /**
     * Injects a fake clock so "due in" is testable without real time passing. Public (like
     * {@code LynxIndexCLI.setConsole}) so tests in the default package can reach it via
     * {@code CommandRegistry.findCommand}.
     */
    public void setNowSecondsSupplier(LongSupplier nowSecondsSupplier) {
        this.nowSecondsSupplier = nowSecondsSupplier;
    }

    private void printRows(ConsoleOutput console, Projects projects, List<AutoRefresh.Entry> rows)
            throws SQLException {
        long now = nowSecondsSupplier.getAsLong();

        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("ID",       6),
            new ConsoleOutput.TableColumn("SOURCE",   40),
            new ConsoleOutput.TableColumn("FOLDER",   28),
            new ConsoleOutput.TableColumn("SCHEDULE", 24),
            new ConsoleOutput.TableColumn("ENABLED",  8),
            new ConsoleOutput.TableColumn("UPDATE",   8),
            new ConsoleOutput.TableColumn("REV",      8),
            new ConsoleOutput.TableColumn("LAST_RUN", 22),
            new ConsoleOutput.TableColumn("STATUS",   30),
            new ConsoleOutput.TableColumn("NEXT",     16),
            new ConsoleOutput.TableColumn("DUE_IN",   12),
            new ConsoleOutput.TableColumn("PROGRESS", 48)
        );
        List<ConsoleOutput.TableRow> tableRows = new ArrayList<>();
        for (AutoRefresh.Entry row : rows) {
            Projects.Entry proj = projects.findById(row.sourceId());
            String sourceName = proj != null ? proj.name() : ("#" + row.sourceId());
            tableRows.add(new ConsoleOutput.TableRow(List.of(
                String.valueOf(row.id()),
                sourceName,
                row.folder() == null ? "<root>" : row.folder(),
                row.isCron() ? "cron " + row.cron() : "every " + row.intervalS() + "s",
                row.enabled() ? "yes" : "no",
                row.updateType() == null || row.updateType().isEmpty() ? "-" : row.updateType(),
                row.lastRevision() == null || row.lastRevision().isEmpty() ? "-"
                    : row.lastRevision().substring(0, Math.min(7, row.lastRevision().length())),
                formatLastRun(row.lastRunAt()),
                formatStatus(row.lastStatus()),
                formatNext(row),
                formatDueIn(row, now),
                formatProgress(row, now))));
        }
        console.printTable(cols, tableRows, tableRows.size() + " schedule row(s)");
    }

    private static String formatLastRun(Long lastRunAt) {
        return lastRunAt == null ? "never" : Instant.ofEpochSecond(lastRunAt).toString();
    }

    /**
     * "ok" and never-run ('-') are unremarkable; anything else ({@code error: ...} or
     * {@code folder_missing}) is prefixed with "!!" so it stands out even with ANSI colors
     * disabled (plain-text output), per the ticket's "visually obvious" requirement.
     */
    private static String formatStatus(String lastStatus) {
        if (lastStatus == null) return "-";
        if (lastStatus.equals("ok") || lastStatus.equals("ok (unchanged)")) return lastStatus;
        return "!! " + lastStatus;
    }

    /**
     * Live progress of a background run of this row ("reconciling 42% (1234/2900 files), 3s
     * ago"), written by the process running the scheduler; '-' when no run is in flight.
     */
    static String formatProgress(AutoRefresh.Entry row, long now) {
        if (row.progress() == null) return "-";
        if (row.progressAt() == null) return row.progress();
        return row.progress() + ", " + Math.max(0, now - row.progressAt()) + "s ago";
    }

    private static final java.time.format.DateTimeFormatter NEXT_FORMAT =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** The row's {@code next_run_at} as local wall-clock time. */
    private static String formatNext(AutoRefresh.Entry row) {
        return Instant.ofEpochSecond(row.nextRunAt()).atZone(java.time.ZoneId.systemDefault()).format(NEXT_FORMAT);
    }

    /** How long until this row is next eligible to run, relative to {@code now} (epoch seconds). */
    private static String formatDueIn(AutoRefresh.Entry row, long now) {
        long remaining = row.nextRunAt() - now;
        if (remaining <= 0) return "now";
        return remaining + "s";
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "auto_refresh_list";
    }

    @Override
    public String getGroup() {
        return "auto_refresh";
    }

    @Override
    public String getGroupTitle() {
        return "Auto-refresh";
    }

}
