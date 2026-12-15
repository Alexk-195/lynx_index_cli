// @file_purpose Implementation of command for hotword "compact"
// @keywords compact compaction Meilisearch index size disk freed pages LMDB shrink
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
//--jtl--imports--end--*

public class CompactCommand extends Command {

    // Argument declarations (generated) 

    public CompactCommand() {
        super("index_compact", "Compact the Meilisearch index: rewrite its files down to the used size after bulk loads (search results unchanged)");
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
        LynxIndexConfiguration config = cli.getConfig();
        MeiliClient meili = MeiliClient.fromConfig(config);
        if (!meili.isReachable()) {
            console.printError("Meilisearch is not reachable at " + config.meili_host
                + ". Start Meilisearch and retry.");
            cli.setExitCode(1);
            return;
        }
        try {
            if (!meili.indexExists(config.meili_index_name)) {
                console.printError("Index '" + config.meili_index_name + "' does not exist - nothing to compact.");
                cli.setExitCode(1);
                return;
            }
            MeiliClient.DiskSize before = meili.diskSize();
            if (!MeiliCompaction.run(meili, config.meili_index_name, console)) {
                cli.setExitCode(1);
                return;
            }
            MeiliClient.DiskSize after = meili.diskSize();
            console.println("Meilisearch instance (all indexes + task queue): file " + MeiliCompaction.formatBytes(before.file())
                + " -> " + MeiliCompaction.formatBytes(after.file())
                + " (used " + MeiliCompaction.formatBytes(after.used()) + ")");
        } catch (java.io.IOException e) {
            console.printError("Meilisearch error: " + e.getMessage());
            cli.setExitCode(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Compact interrupted.");
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "compact";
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
