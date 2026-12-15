// @file_purpose Implementation of command for hotword "refresh"
// @keywords refresh update reconcile mtime walk chunks prune Meilisearch folder scoped
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import lynxindex.refresh.MeiliGate;
import lynxindex.refresh.ProgressListener;
import lynxindex.refresh.RefreshResult;
import lynxindex.refresh.SourceRefresher;
//--jtl--imports--end--*

public class RefreshCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Project/source name (required; use refresh_all for every source, source_list to see the names)");
    private final PathArg dir = new PathArg("dir", false, null, "Root directory to walk; required the first time a source is indexed (it creates the source), optional afterwards - read from the database");
    private final IntegerArg max_file_kb = new IntegerArg("max_file_kb", false, null, "Skip files larger than this size in KB (0 = no limit). Remembered per source: omit it to reuse the source's stored limit (512 if none was ever given)");
    private final StringArg folder = new StringArg("folder", false, null, "Subfolder of the source root to scope this refresh to (relative path under the source; empty = whole source)");

    public RefreshCommand() {
        super("refresh", "Update an indexed source (or create one with --dir): add new files, re-chunk changed, prune deleted, skip unchanged");
        args.addFlag(source);
        args.addFlag(dir);
        args.addFlag(max_file_kb);
        args.addFlag(folder);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        String sourceName = this.source.get();
        String dirStr = this.dir.get();
        Integer maxFileKbVal = this.max_file_kb.get();
        String folderArg = this.folder.get();

        // No source: an error with a hint (it used to print the source table with exit 0, ticket 2982)
        if (sourceName == null || sourceName.isEmpty()) {
            missingSource(cli);
            return;
        }

        // Same normalization/validation the auto_refresh schedule DAL uses (#1592), so a bad
        // --folder is rejected here with a readable message rather than silently walking the
        // wrong (or an empty) tree.
        String normalizedFolder;
        try {
            normalizedFolder = AutoRefresh.normalizeFolder(folderArg);
        } catch (SQLException e) {
            cli.getConsole().printError("Invalid --folder: " + e.getMessage());
            return;
        }

        refreshOneSource(cli, sourceName, dirStr, maxFileKbVal, normalizedFolder);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*

    /** Ticket 1975: every DB access below is its own read unit / write chunk. */
    @Override
    public boolean isChunked() { return true; }

    /** Ticket 1973: stops between two files (see refreshOneSource), DB and Meilisearch consistent. */
    @Override
    public boolean isCancellable() { return true; }

    /** No-op checkpoint for foreground callers: nothing to pause/interrupt-check against. */
    private static final Runnable NO_OP_CHECKPOINT = () -> {};

    public static RefreshResult refreshOneSource(LynxIndexCLI cli, String sourceName,
                                                  String dirStr, Integer maxFileKbVal) {
        return refreshOneSource(cli, sourceName, dirStr, maxFileKbVal, new MeiliGate(), null, NO_OP_CHECKPOINT, true, null);
    }

    public static RefreshResult refreshOneSource(LynxIndexCLI cli, String sourceName,
                                                  String dirStr, Integer maxFileKbVal,
                                                  MeiliGate meiliGate) {
        return refreshOneSource(cli, sourceName, dirStr, maxFileKbVal, meiliGate, null, NO_OP_CHECKPOINT, true, null);
    }

    /**
     * Scoped refresh for foreground/CLI callers (e.g. {@code refresh --folder}): {@code folder}
     * null/empty means the whole source root, exactly like the other overloads.
     */
    public static RefreshResult refreshOneSource(LynxIndexCLI cli, String sourceName,
                                                  String dirStr, Integer maxFileKbVal,
                                                  String folder) {
        return refreshOneSource(cli, sourceName, dirStr, maxFileKbVal, new MeiliGate(), folder, NO_OP_CHECKPOINT, true, null);
    }

    /** Full form (gate, folder scope, checkpoint, verbosity, listener): see {@link SourceRefresher#refresh}. */
    public static RefreshResult refreshOneSource(LynxIndexCLI cli, String sourceName,
                                                  String dirStr, Integer maxFileKbVal,
                                                  MeiliGate meiliGate, String folder,
                                                  Runnable checkpoint, boolean verbose,
                                                  ProgressListener listener) {
        return SourceRefresher.refresh(new SourceRefresher.Request(cli, sourceName, dirStr, maxFileKbVal,
            meiliGate, folder, checkpoint, verbose, listener));
    }

    /** Error for a refresh without --source: names the ways out and the known sources, exit code 1. */
    private void missingSource(LynxIndexCLI cli) {
        ConsoleOutput console = cli.getConsole();
        cli.setExitCode(1);
        List<String> names;
        try {
            Projects projects = new Projects(Database.getConnection());
            names = Database.read(() -> projects.listAllWithCounts()).stream()
                .map(Projects.SourceSummary::name).toList();
        } catch (SQLException e) {
            names = List.of();
        }
        console.printError(PN.refresh + " needs --source <name> (or use " + PN.refresh_all + " for every source); "
            + (names.isEmpty() ? "no sources indexed yet, create one with --dir <path> --source <name>"
                               : "sources: " + String.join(", ", names)));
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "refresh";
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
