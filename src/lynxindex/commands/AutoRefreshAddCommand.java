// @file_purpose Implementation of command for hotword "auto_refresh_add"
// @keywords auto_refresh add schedule interval cron folder background operator
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class AutoRefreshAddCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", true, null, "Name of an existing source/project to schedule");
    private final StringArg folder = new StringArg("folder", false, null, "Subfolder of the source root to scope this schedule row to (relative path; omit for the whole source)");
    private final IntegerArg interval = new IntegerArg("interval", false, null, "Seconds between auto-refreshes for this row; must be >= 60. Exactly one of interval and cron is required");
    private final StringArg cron = new StringArg("cron", false, null, "5-field cron expression (local time), e.g. \"0 1/6 * * *\"; or @hourly/@daily/@weekly/@monthly/@yearly. Exactly one of interval and cron is required");
    private final StringArg update_type = new StringArg("update_type", false, null, "Update action before each refresh: 'git' = git pull --ff-only in the source root (omit for none)");

    public AutoRefreshAddCommand() {
        super("auto_refresh_add", "Add a background auto-refresh schedule row for a source (or one of its subfolders)");
        args.addFlag(source);
        args.addFlag(folder);
        args.addFlag(interval);
        args.addFlag(cron);
        args.addFlag(update_type);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        addSchedule(cli, this.source.get(), this.folder.get(),
            this.interval.isSet() ? this.interval.get() : null,
            this.cron.isSet() ? this.cron.get() : null, this.update_type.get());
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /**
     * Shared body of auto_refresh_add (also used by add_git_repo, ticket 2940). Prints its own
     * messages and sets exit code 1 on failure.
     *
     * @return true when the row was added
     */
    public static boolean addSchedule(LynxIndexCLI cli, String source, String folder, Integer interval,
                                      String cron, String updateType) {
        ConsoleOutput console = cli.getConsole();
        String sourceName = source;
        String folderArg = folder;
        Integer intervalVal = interval;
        String cronVal = cron;
        if ((intervalVal == null) == (cronVal == null)) {
            console.printError("Invalid " + PN.auto_refresh_add + ": pass exactly one of --interval <seconds> and --cron \"<expression>\""
                + (intervalVal == null ? " (neither given)." : " (both given)."));
            cli.setExitCode(1);
            return false;
        }

        Projects projects = new Projects(Database.getConnection());
        Projects.Entry proj;
        try {
            proj = Database.read(() -> projects.findByName(sourceName));
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            cli.setExitCode(1);
            return false;
        }
        if (proj == null) {
            console.printError("Source '" + sourceName + "' not found. See " + PN.list_sources + ".");
            cli.setExitCode(1);
            return false;
        }

        AutoRefresh autoRefresh = new AutoRefresh(Database.getConnection());
        AutoRefresh.Entry row;
        try {
            row = Database.writeChunk(() -> autoRefresh.add(proj.id(), folderArg, intervalVal, cronVal, updateType));
        } catch (SQLException e) {
            // AutoRefresh.add() already produces readable messages for every rejection this
            // command needs to surface: '..'/absolute folders, a folder missing on disk, an
            // unknown source id, a bad cron expression (the parser message names the field) and interval_s < AutoRefresh.MIN_INTERVAL_S (which explains
            // itself — the scheduler tick is that same 60s floor).
            console.printError("Invalid " + PN.auto_refresh_add + ": " + e.getMessage());
            cli.setExitCode(1);
            return false;
        }

        String folderLabel = row.folder() == null ? "<root>" : row.folder();
        console.printSuccess("Added auto_refresh row " + row.id() + " for source '" + sourceName
            + "' folder=" + folderLabel + (row.isCron() ? " cron=" + row.cron() : " interval=" + row.intervalS() + "s")
            + (row.updateType() != null ? " update_type=" + row.updateType() : ""));
        return true;
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "auto_refresh_add";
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
