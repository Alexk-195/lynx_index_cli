// @file_purpose Implementation of command for hotword "report_delete"
// @keywords report delete remove id name
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class ReportDeleteCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg report = new StringArg("report", true, null, "Report id (number) or unique name");

    public ReportDeleteCommand() {
        super("report_remove", "Delete a stored report by id or name");
        args.setTextArgument(report);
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
        try {
            Reports reports = new Reports(Database.getConnection());
            Reports.Entry r = reports.findByIdOrName(report.get());
            if (r == null) {
                console.printError("No report '" + report.get() + "' (list them with " + PN.report_list + ")");
                return;
            }
            Database.inTransaction(() -> { reports.delete(r.id()); });
            console.println("Report " + r.id() + " '" + r.name() + "' deleted.");
        } catch (SQLException e) {
            console.printError("SQL error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "report_delete";
    }

    @Override
    public String getGroup() {
        return "report";
    }

    @Override
    public String getGroupTitle() {
        return "Reports";
    }

}
