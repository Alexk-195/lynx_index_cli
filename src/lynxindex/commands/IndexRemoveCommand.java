// @file_purpose Implementation of command for hotword "index_remove"
// @keywords remove delete file index chunks FTS nodes Meilisearch
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
//--jtl--imports--end--*

public class IndexRemoveCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg path = new StringArg("path", true, null, "Project-prefixed node path to remove (e.g. myproject/src/foo.c)");

    public IndexRemoveCommand() {
        super("index_remove", "Remove an indexed file from SQLite, nodes_fts, and Meilisearch by node path");
        args.setTextArgument(path);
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
        String nodePath = this.path.get();

        Connection conn = Database.getConnection();
        Nodes nodes = new Nodes(conn);
        Chunks chunks = new Chunks(conn);
        NodesFts nodesFts = new NodesFts(conn);

        try {
            Nodes.Entry node = Database.read(() -> nodes.findByPath(nodePath));
            if (node == null) {
                console.printError("Node not found in index: " + nodePath);
                return;
            }

            Database.writeChunk(() -> {
                chunks.removeByPath(nodePath);
                nodesFts.delete(node.id());
                nodes.delete(node.id());
            });

            // Ticket 3023: the trigger listed the file as pending; remove its grep index entry (no-op without an index).
            String indexError = GrepIndexMaintainer.catchUp(node.projectId(), Database.writeChunkRows(cli.getConfig()));
            if (indexError != null) console.printWarning("Grep index not updated: " + indexError);

            // Sync Meilisearch (best-effort: SQLite is already clean)
            LynxIndexConfiguration config = cli.getConfig();
            MeiliClient meili = MeiliClient.fromConfig(config);
            if (meili.isReachable()) {
                String filter = "path = " + lynxindex.SearchFilters.quote(nodePath);
                long task = meili.deleteDocumentsByFilter(config.meili_index_name, filter);
                meili.waitForTask(task, 30_000);
                console.println("Removed: " + nodePath + "  (SQLite + FTS + Meilisearch)");
            } else {
                console.println("Removed: " + nodePath
                    + "  (SQLite + FTS; Meilisearch unreachable — run '" + PN.reindex + "' to sync)");
            }

        } catch (SQLException e) {
            console.printError("Database error: " + e.getMessage());
        } catch (IOException | InterruptedException e) {
            console.printError("Meilisearch error: " + e.getMessage());
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Ticket 1975: one write chunk for the delete; the Meilisearch wait holds no gate. */
    @Override
    public boolean isChunked() { return true; }

//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "index_remove";
    }

    @Override
    public String getGroup() {
        return "index";
    }

    @Override
    public String getGroupTitle() {
        return "Index";
    }

}
