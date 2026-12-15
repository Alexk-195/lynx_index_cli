// @file_purpose Implementation of command for hotword "set_summary"
// @keywords set summary store externally-authored sidecar bulk-load
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
//--jtl--imports--end--*

public class SetSummaryCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg path = new StringArg("path", false, null, "Project-prefixed node path (e.g. myproject/src/foo.c)");
    private final StringArg text = new StringArg("text", false, null, "Inline summary text (use empty string to clear)");
    private final PathArg file = new PathArg("file", false, null, "Path to a file whose contents become the summary");
    private final PathArg bulk = new PathArg("bulk", false, null, "Path to a sidecar file with many path->summary pairs (TSV or JSON)");

    public SetSummaryCommand() {
        super("source_set_summary", "Store an externally-authored summary for a node, or bulk-load from a sidecar file");
        args.setTextArgument(path);
        args.addFlag(text);
        args.addFlag(file);
        args.addFlag(bulk);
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

        if (bulk.isSet()) {
            runBulk(console, bulk.get());
            return;
        }

        // Single-node mode requires a path
        String nodePath = path.get();
        if (nodePath == null || nodePath.isBlank()) {
            console.printError("Usage: " + "source_set_summary" + " <path> (--text <text> | --file <path>), or " + "source_set_summary" + " --bulk <sidecar>");
            return;
        }

        // Exactly one of --text or --file must be given
        if (text.isSet() && file.isSet()) {
            console.printError("Specify either --text or --file, not both");
            return;
        }
        if (!text.isSet() && !file.isSet()) {
            console.printError("One of --text or --file is required");
            return;
        }

        String summaryText;
        if (text.isSet()) {
            summaryText = text.get();
        } else {
            Path filePath = Path.of(file.get());
            try {
                summaryText = Files.readString(filePath);
            } catch (IOException e) {
                console.printError("Cannot read file: " + e.getMessage());
                return;
            }
        }

        // Blank text → clear (NULL)
        String finalText = (summaryText == null || summaryText.isBlank()) ? null : summaryText;

        try {
            Nodes nodes = new Nodes(Database.getConnection());
            Nodes.Entry node = nodes.findByPath(nodePath);
            if (node == null) {
                console.printError("Unknown path: " + nodePath);
                return;
            }
            Database.inTransaction(() -> nodes.setSummary(node.id(), finalText));
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return;
        }

        if (finalText == null) {
            console.println("Cleared summary for: " + nodePath);
        } else {
            console.println("Set summary for: " + nodePath);
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    private void runBulk(ConsoleOutput console, String sidecarPath) {
        String content;
        try {
            content = Files.readString(Path.of(sidecarPath));
        } catch (IOException e) {
            console.printError("Cannot read sidecar file: " + e.getMessage());
            return;
        }

        List<SidecarParser.Entry> entries;
        try {
            entries = SidecarParser.parse(content);
        } catch (IllegalArgumentException e) {
            console.printError("Sidecar parse error: " + e.getMessage());
            return;
        }

        int set = 0, skipped = 0;
        try {
            Nodes nodes = new Nodes(Database.getConnection());
            for (SidecarParser.Entry e : entries) {
                Nodes.Entry node = nodes.findByPath(e.path());
                if (node == null) {
                    skipped++;
                    continue;
                }
                String finalText = (e.summary() == null || e.summary().isBlank()) ? null : e.summary();
                final long nodeId = node.id();
                Database.inTransaction(() -> nodes.setSummary(nodeId, finalText));
                set++;
            }
        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
            return;
        }

        console.println(String.format("Bulk " + "source_set_summary" + ": set=%d  skipped-unknown-path=%d", set, skipped));
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "set_summary";
    }

    @Override
    public String getGroup() {
        return "sources";
    }

    @Override
    public String getGroupTitle() {
        return "Sources";
    }

    @Override
    public String getExtendedHelp() {
        return "Stores or clears an externally written summary on a node. Single mode: source_set_summary <path> --text \"inline text\" or source_set_summary <path> --file /path/to/summary.txt (exactly one of the two). Empty or blank text, or an empty file, clears the summary back to NULL. An unknown path is an error.\n\nBulk mode: source_set_summary --bulk /path/to/sidecar. TSV format: one entry per line, path<TAB>summary text, lines starting with '#' are comments. JSON format: a flat object {\"project/src/foo.c\": \"Handles HTTP routing\", ...}. The result line reports set=N and skipped-unknown-path=M.\n\nSummaries are stored in SQLite only. CLI-only, operator command: not exposed over MCP (admin-side write, like index_file, index_push and refresh).";
    }
}
