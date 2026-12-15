// @file_purpose Implementation of command for hotword "report_add"
// @keywords report add store save SELECT views v_files v_elements parameters
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.List;
//--jtl--imports--end--*

public class ReportAddCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg name = new StringArg("name", true, null, "Report name: [a-z][a-z0-9_-]*, at most 64 characters, unique");
    private final StringArg description = new StringArg("description", true, null, "What the report answers (at most 300 characters)");
    private final StringArg sql = new StringArg("sql", true, null, "One SELECT or WITH ... SELECT that reads only v_files and v_elements; values as :name parameters");
    private final StringArg params = new StringArg("params", false, null, "Declared parameters, comma separated: name or name:int or name:real (default type text); each must be used as :name in the SQL");

    public ReportAddCommand() {
        super("report_add", "Store a named report (one SELECT over v_files / v_elements, with description and declared :parameters); rejected at once when it is not valid");
        args.setTextArgument(name);
        args.addFlag(description);
        args.addFlag(sql);
        args.addFlag(params);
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
            String reportName = ReportSql.checkName(name.get());
            String desc = ReportSql.checkDescription(description.get());
            List<ReportSql.Param> declared = ReportSql.parseParams(params.get());
            // Validate on the hardened read-only connection first (nothing is written when it is refused).
            ReportSql.validate(Database.getPath(), sql.get(), declared);
            Reports reports = new Reports(Database.getConnection());
            if (reports.count() >= Reports.MAX_REPORTS) {
                console.printError("Rejected: too many reports (max " + Reports.MAX_REPORTS + "); delete one with " + PN.report_delete);
                return;
            }
            if (reports.findByIdOrName(reportName) != null) {
                console.printError("Rejected: a report named '" + reportName + "' exists; " + PN.report_delete + " it first");
                return;
            }
            long[] id = new long[1];
            Database.inTransaction(() -> { id[0] = reports.add(reportName, desc, sql.get().strip(), ReportSql.formatParams(declared)); });
            console.println("Report " + id[0] + " '" + reportName + "' stored. Run it with: " + PN.report_run + " " + id[0]);
        } catch (ReportSql.Rejected e) {
            console.printError("Rejected: " + e.getMessage());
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
        return "report_add";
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
