// @file_purpose Implementation of command for hotword "auto_refresh_trigger"
// @keywords auto_refresh trigger run now immediately refresh schedule row id operator
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class AutoRefreshTriggerCommand extends Command {

    // Argument declarations (generated) 
    private final IntegerArg id = new IntegerArg("id", true, null, "id of the schedule row to trigger (see auto_refresh_list)");

    public AutoRefreshTriggerCommand() {
        super("auto_refresh_trigger", "Set an auto-refresh row's due_in to 0 so the scheduler runs it on its next tick");
        args.addFlag(id);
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
        int idVal = this.id.get();
        AutoRefresh autoRefresh = new AutoRefresh(Database.getConnection());
        try {
            AutoRefresh.Entry row = autoRefresh.findById(idVal);
            if (row == null) {
                console.printError("No auto_refresh row with id " + idVal + ". See " + PN.auto_refresh_list + ".");
                cli.setExitCode(1);
                return;
            }
            if (!row.enabled()) {
                console.printError("auto_refresh row " + idVal + " is disabled - the scheduler ignores it. "
                    + "Enable it first: " + PN.auto_refresh_set + " " + idVal + " --enabled true");
                cli.setExitCode(1);
                return;
            }
            if (row.progress() != null) {
                console.printError("auto_refresh row " + idVal + " is running right now (" + row.progress() + ").");
                cli.setExitCode(1);
                return;
            }
            autoRefresh.requestRun(idVal, System.currentTimeMillis() / 1000L);
            console.printSuccess("auto_refresh row " + idVal + " is now due (due_in 0). The scheduler runs it on its next tick "
                + "(within 60 seconds); nothing was refreshed by this command.");
            console.printInfo("Needs a running scheduler (--auto-refresh) in some process; follow it with " + PN.auto_refresh_list + ".");
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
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
        return "auto_refresh_trigger";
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
