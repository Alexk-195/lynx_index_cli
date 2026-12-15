// @file_purpose Implementation of command for hotword "auto_refresh_remove"
// @keywords auto_refresh remove delete schedule row id operator
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class AutoRefreshRemoveCommand extends Command {

    // Argument declarations (generated) 
    private final IntegerArg id = new IntegerArg("id", true, null, "id of the schedule row to remove (see auto_refresh_list)");

    public AutoRefreshRemoveCommand() {
        super("auto_refresh_remove", "Remove an auto-refresh schedule row by id");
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
            boolean removed = autoRefresh.remove(idVal);
            if (!removed) {
                console.printError("No auto_refresh row with id " + idVal + ". See " + PN.auto_refresh_list + ".");
                cli.setExitCode(1);
                return;
            }
            console.printSuccess("Removed auto_refresh row " + idVal);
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
        return "auto_refresh_remove";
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
