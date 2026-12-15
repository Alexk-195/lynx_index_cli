// @file_purpose Implementation of command for hotword "report_list"
// @keywords report list reports stored id name description params
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class ReportListCommand extends Command {

    // Argument declarations (generated) 
    private final BooleanArg sql = new BooleanArg("sql", false, false, "Also print the SQL of every report");

    public ReportListCommand() {
        super("report_list", "List stored reports (id, name, description, params); --sql true also prints the SQL");
        args.addFlag(sql);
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
            java.util.List<Reports.Entry> all = new Reports(Database.getConnection()).list();
            if (all.isEmpty()) {
                console.println("(no reports; add one with " + PN.report_add + ")");
                return;
            }
            boolean withSql = Boolean.TRUE.equals(sql.get());
            StringBuilder sb = new StringBuilder();
            for (Reports.Entry r : all) {
                sb.append(r.id()).append(" | ").append(r.name()).append(" | ").append(r.description())
                  .append(" | params: ").append(r.params().isEmpty() ? "-" : r.params()).append('\n');
                if (withSql) sb.append("    ").append(r.sql().replace("\n", "\n    ")).append('\n');
            }
            sb.append('(').append(all.size()).append(all.size() == 1 ? " report)" : " reports)");
            console.println(sb.toString());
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
        return "report_list";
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
