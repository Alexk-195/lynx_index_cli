// @file_purpose Implementation of command for hotword "auto_refresh_set"
// @keywords auto_refresh set update change enable disable interval cron folder update_type git schedule row id operator
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class AutoRefreshSetCommand extends Command {

    // Argument declarations (generated) 
    private final IntegerArg id = new IntegerArg("id", true, null, "id of the schedule row to change (see auto_refresh_list)");
    private final IntegerArg interval = new IntegerArg("interval", false, null, "New seconds between auto-refreshes; must be >= 60 (switches the row to interval mode)");
    private final StringArg cron = new StringArg("cron", false, null, "New 5-field cron expression, e.g. \"0 1/6 * * *\" (switches the row to cron mode)");
    private final StringArg folder = new StringArg("folder", false, null, "New subfolder of the source root (relative path; empty or '.' = whole source)");
    private final BooleanArg enabled = new BooleanArg("enabled", false, null, "true to enable or false to disable the row");
    private final StringArg update_type = new StringArg("update_type", false, null, "Update action before refresh: 'git' (git pull --ff-only in the source root) or empty for none");

    public AutoRefreshSetCommand() {
        super("auto_refresh_set", "Change options of an existing auto-refresh schedule row by id: interval, cron, folder, enabled, update_type");
        args.addFlag(id);
        args.addFlag(interval);
        args.addFlag(cron);
        args.addFlag(folder);
        args.addFlag(enabled);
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
        ConsoleOutput console = cli.getConsole();
        long idVal = this.id.get();
        if (!interval.isSet() && !cron.isSet() && !folder.isSet() && !enabled.isSet() && !update_type.isSet()) {
            console.printError("Nothing to change: pass at least one of --interval, --cron, --folder, --enabled, --update_type.");
            cli.setExitCode(1);
            return;
        }
        AutoRefresh autoRefresh = new AutoRefresh(Database.getConnection());
        try {
            boolean changed = autoRefresh.update(idVal,
                interval.isSet() ? interval.get() : null,
                cron.isSet() ? cron.get() : null,
                folder.isSet(), folder.get(),
                enabled.isSet() ? enabled.get() : null,
                update_type.isSet(), update_type.get());
            if (!changed) {
                console.printError("No auto_refresh row with id " + idVal + ". See " + PN.auto_refresh_list + ".");
                cli.setExitCode(1);
                return;
            }
            AutoRefresh.Entry row = autoRefresh.findById(idVal);
            console.printSuccess("Updated auto_refresh row " + idVal
                + " folder=" + (row.folder() == null ? "<root>" : row.folder())
                + (row.isCron() ? " cron=" + row.cron() : " interval=" + row.intervalS() + "s")
                + " enabled=" + (row.enabled() ? "yes" : "no")
                + " update_type=" + (row.updateType() == null ? "-" : row.updateType()));
        } catch (SQLException e) {
            console.printError("Invalid " + PN.auto_refresh_set + ": " + e.getMessage());
            cli.setExitCode(1);
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "auto_refresh_set";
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
