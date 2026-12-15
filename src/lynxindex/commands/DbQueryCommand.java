// @file_purpose Implementation of command for hotword "db_query"
// @keywords database SQL query SELECT read-only Sqlite3 elements nodes structure table results
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
//--jtl--imports--end--*

public class DbQueryCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg sql = new StringArg("sql", true, null, "One SELECT or WITH ... SELECT statement");
    private final IntegerArg limit = new IntegerArg("limit", false, 200, "Maximum rows returned (default 200, hard cap 1000); the footer says when it cut the result");

    public DbQueryCommand() {
        super("db_query", "Read-only SQL: a single SELECT over the index database (sources, files, chunks, structural elements) as a text table; row limit and timeout apply");
        args.setTextArgument(sql);
        args.addFlag(limit);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        // Read lane: the command holds the read side of the DB gate, so no write chunk runs and
        // the second (read-only) connection sees every committed row. Worst case it holds the
        // gate for ReadOnlySql.TIMEOUT_MS.
        Integer lim = limit.get();
        int rows = lim == null ? ReadOnlySql.DEFAULT_LIMIT : lim;
        try {
            cli.getConsole().println(ReadOnlySql.run(Database.getPath(), sql.get(), rows));
        } catch (ReadOnlySql.Rejected e) {
            cli.getConsole().printError("Rejected: " + e.getMessage());
        } catch (SQLException e) {
            cli.getConsole().printError("SQL error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "db_query";
    }

    @Override
    public String getGroup() {
        return "system";
    }

    @Override
    public String getGroupTitle() {
        return "System";
    }

}
