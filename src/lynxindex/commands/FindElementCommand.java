// @file_purpose Implementation of command for hotword "find_element"
// @keywords find element definition class function method field symbol name qualified outline members Tree-sitter
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.Connection;
import java.sql.SQLException;
//--jtl--imports--end--*

public class FindElementCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg name = new StringArg("name", true, null, "Simple name (sqlFor), partially qualified (HitElements.sqlFor) or qualified name; . and :: are equivalent; case-sensitive; * is a wildcard; a name with parentheses (sqlFor(int)) matches that exact signature, otherwise all overloads match");
    private final StringArg kind = new StringArg("kind", false, null, "Element kinds: codes (mth,fn) or the words type (cls ifc st enm), callable (mth fn ctor), field (fld prp ev); default every kind except ns (namespace only with kind=ns)");
    private final StringArg source = new StringArg("source", false, null, "Filter by source/project name — single string \"linux\", comma-separated \"linux,myrepo\", or JSON array [\"linux\",\"myrepo\"]; unknown names are an error");
    private final BooleanArg members = new BooleanArg("members", false, false, "Under each type-like match (class, interface, struct, enum, namespace) list its members one level deep, also Go and Rust methods defined in other files (cap 100 per match)");
    private final IntegerArg limit = new IntegerArg("limit", false, 20, "Maximum number of matches (default 20, max 200)");

    public FindElementCommand() {
        super("search_by_element", "Find a structural element (class, function, method, field) by simple, partially qualified or qualified name; one line per match with the line range including its doc comment");
        args.setTextArgument(name);
        args.addFlag(kind);
        args.addFlag(source);
        args.addFlag(members);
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
        // Read lane: the read gate is held, so the second (read-only) connection sees every committed row.
        ConsoleOutput console = cli.getConsole();
        try {
            String srcErr = Projects.checkSources(source.get());
            if (srcErr != null) { console.printError(srcErr); return; }
            try (Connection conn = ReadOnlySql.openReadOnly(Database.getPath())) {
                console.println(ElementQueries.find(conn, name.get(), kind.get(), SearchCommand.parseSources(source.get()),
                    Boolean.TRUE.equals(members.get()), limit.get(), ReadOnlySql.elementTimeoutMs()));
            }
        } catch (ElementQueries.BadRequest e) {
            console.printError(e.getMessage());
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
        return "find_element";
    }

    @Override
    public String getGroup() {
        return "search";
    }

    @Override
    public String getGroupTitle() {
        return "Search";
    }

}
