// @file_purpose Implementation of command for hotword "recent"
// @keywords recent modified files mtime newest list changed
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
//--jtl--imports--end--*

public class RecentCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Limit to this source/project — single \"linux\", comma-separated \"linux,myrepo\", or JSON array");
    private final IntegerArg limit = new IntegerArg("limit", false, 20, "Maximum number of files to return (default 20)");

    public RecentCommand() {
        super("search_recent", "List recently modified indexed files, newest first, with mtime and size");
        args.addFlag(source);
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
        ConsoleOutput console = cli.getConsole();
        String sourceName = this.source.get();
        int limitVal = this.limit.get() != null ? this.limit.get() : 20;

        List<String> sources = SearchCommand.parseSources(sourceName);

        List<Nodes.Entry> files;
        try {
            files = new Nodes(Database.getConnection()).listRecentFiles(sources, limitVal);
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return;
        }

        if (files.isEmpty()) {
            console.printInfo("No indexed files found"
                + (sources.isEmpty() ? "." : " for source(s): " + sourceName));
            return;
        }
        printResults(console, files);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    private static final DateTimeFormatter MTIME_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private static void printResults(ConsoleOutput console, List<Nodes.Entry> files) {
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("UID", 14),
            new ConsoleOutput.TableColumn("MODIFIED (UTC)", 18),
            new ConsoleOutput.TableColumn("SIZE", 10),
            new ConsoleOutput.TableColumn("PATH", 80)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (Nodes.Entry f : files) {
            String when = f.mtime() != null
                ? MTIME_FMT.format(Instant.ofEpochSecond(f.mtime())) : "-";
            String size = f.sizeBytes() != null ? f.sizeBytes() + "B" : "-";
            rows.add(new ConsoleOutput.TableRow(List.of(Uid.format(Uid.Kind.FILE, f.id()), when, size, f.path())));
        }
        console.printTable(cols, rows, files.size() + " file(s)");
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "recent";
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
