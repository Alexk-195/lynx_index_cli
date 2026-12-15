// @file_purpose Implementation of command for hotword "list_sources"
// @keywords list sources repos projects description paths revision inventory
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
//--jtl--imports--end--*

public class ListSourcesCommand extends Command {

    // Argument declarations (generated) 
    private final BooleanArg detailed = new BooleanArg("detailed", false, false, "Also show path, revision, recursive flag, size limit and .h language for each source");

    public ListSourcesCommand() {
        super("source_list", "List all indexed sources with name and description; pass --detailed for path, revision, recursive flag, size limit and .h language");
        args.addFlag(detailed);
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
        Projects projects = new Projects(Database.getConnection());
        boolean detailedVal = Boolean.TRUE.equals(this.detailed.get());

        try {
            List<Projects.Info> sources = projects.listInfo();
            if (sources.isEmpty()) {
                console.printInfo("No sources indexed.");
                return;
            }
            printTable(console, sources, detailedVal);
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Default: name + description. --detailed adds path, revision, recursive flag and size limit. No counting. */
    private static void printTable(ConsoleOutput console, List<Projects.Info> sources, boolean detailed) {
        List<ConsoleOutput.TableColumn> cols = new ArrayList<>();
        cols.add(new ConsoleOutput.TableColumn("SOURCE", 24));
        cols.add(new ConsoleOutput.TableColumn("DESCRIPTION", 60));
        if (detailed) {
            cols.add(new ConsoleOutput.TableColumn("PATH", 40));
            cols.add(new ConsoleOutput.TableColumn("REVISION", 48));
            cols.add(new ConsoleOutput.TableColumn("RECURSIVE", 9));
            cols.add(new ConsoleOutput.TableColumn("MAX_FILE_KB", 14));
            cols.add(new ConsoleOutput.TableColumn("H_LANGUAGE", 11));
        }
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (Projects.Info s : sources) {
            List<String> cells = new ArrayList<>();
            cells.add(s.name());
            cells.add(s.description() != null && !s.description().isBlank() ? s.description() : "-");
            if (detailed) {
                cells.add(s.path() != null ? s.path() : "-");
                cells.add(s.sourceRevision() != null ? s.sourceRevision() : "-");
                cells.add(s.recursive() ? "yes" : "no");
                cells.add(Projects.formatMaxFileKb(s.maxFileKb()));
                cells.add(s.hLanguage() != null ? s.hLanguage() : "c (default)");
            }
            rows.add(new ConsoleOutput.TableRow(cells));
        }
        console.printTable(cols, rows, sources.size() + " source(s)");
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "list_sources";
    }

    @Override
    public String getGroup() {
        return "sources";
    }

    @Override
    public String getGroupTitle() {
        return "Sources";
    }

}
