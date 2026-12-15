// @file_purpose Implementation of command for hotword "report_examples"
// @keywords report examples install seed built-in largest files extension skipped parse errors overview kinds undocumented longest
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class ReportExamplesCommand extends Command {

    // Argument declarations (generated) 

    public ReportExamplesCommand() {
        super("report_add_examples", "Install the built-in example reports (largest_files, files_per_extension, skipped_files, parse_errors, source_overview, element_kinds, undocumented_elements, longest_functions); existing names are left alone, delete any with report_remove");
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
            java.util.List<ReportExamples.Example> todo = ReportExamples.pending(reports, Database.getPath());
            Database.inTransaction(() -> {
                try {
                    ReportExamples.store(reports, todo);
                } catch (ReportSql.Rejected e) {
                    throw new SQLException(e.getMessage(), e);
                }
            });
            java.util.List<String> added = todo.stream().map(ReportExamples.Example::name).toList();
            int total = ReportExamples.ALL.size();
            console.println(added.isEmpty()
                ? "All " + total + " example reports are already present (or the report limit is reached)."
                : "Installed " + added.size() + " of " + total + " example reports: " + String.join(", ", added)
                    + ". List them with " + PN.report_list + "; delete any with " + PN.report_delete + ".");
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
        return "report_examples";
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
