// @file_purpose Registers all CLI commands with the CommandRegistry
// @keywords registerAllCommands CommandRegistry register commands
// Generated from commands/groups/*.def and commands/commands_registrar.jtl.
// To change hotword/description/debug status: edit commands/groups/*.def and regenerate with: ./run.sh generate
package lynxindex;
import lynxindex.commands.*;

/**
 * Centralized registration of all CLI commands. This class is responsible for instantiating
 * each command and registering it with the CommandRegistry. This keeps the main CLI class
 * clean and allows for easy modification of available commands.
 *
 * Commands marked debug() in the group files are only registered when includeDebugCommands is true.
 *
 * Keep commands sorted by hotword; order is controlled by the template (commands_registrar.jtl).
 */
public class CommandRegistrar {

    public static void registerAllCommands(CommandRegistry registry, boolean includeDebugCommands) {
        registry.registerGroup("search", "Search");
        registry.registerGroup("read", "Read");
        registry.registerGroup("sources", "Sources");
        registry.registerGroup("index", "Index");
        registry.registerGroup("auto_refresh", "Auto-refresh");
        registry.registerGroup("report", "Reports");
        registry.registerGroup("system", "System");
        registry.register(new AddGitRepoCommand(), CommandLane.EXCLUSIVE);
        registry.register(new AddSourceCommand(), CommandLane.EXCLUSIVE);
        registry.register(new AutoRefreshAddCommand(), CommandLane.EXCLUSIVE);
        registry.register(new AutoRefreshListCommand(), CommandLane.READ);
        registry.register(new AutoRefreshRemoveCommand(), CommandLane.EXCLUSIVE);
        registry.register(new AutoRefreshSetCommand(), CommandLane.EXCLUSIVE);
        registry.register(new AutoRefreshTriggerCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ChangeSourceCommand(), CommandLane.EXCLUSIVE);
        registry.register(new CompactCommand(), CommandLane.EXCLUSIVE);
        registry.register(new CountCommand(), CommandLane.READ);
        registry.register(new DbQueryCommand(), CommandLane.READ);
        registry.register(new DuplicatesCommand(), CommandLane.READ);
        registry.register(new EvalCommand(), CommandLane.EXCLUSIVE);
        registry.register(new FindElementCommand(), CommandLane.READ);
        registry.register(new FindFilesCommand(), CommandLane.READ);
        registry.register(new GrepCommand(), CommandLane.READ);
        registry.register(new GrepIndexCommand(), CommandLane.EXCLUSIVE);
        registry.register(new HelpCommand(), CommandLane.READ);
        registry.register(new IndexFileCommand(), CommandLane.EXCLUSIVE);
        registry.register(new IndexRemoveCommand(), CommandLane.EXCLUSIVE);
        registry.register(new InitCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ListFolderCommand(), CommandLane.READ);
        registry.register(new ListSourcesCommand(), CommandLane.READ);
        registry.register(new OutlineCommand(), CommandLane.READ);
        registry.register(new ReadElementCommand(), CommandLane.READ);
        registry.register(new ReadFileLinesCommand(), CommandLane.READ);
        registry.register(new RecentCommand(), CommandLane.READ);
        registry.register(new RefreshCommand(), CommandLane.EXCLUSIVE);
        registry.register(new RefreshAllCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ReindexCommand(), CommandLane.EXCLUSIVE);
        registry.register(new RemoveSourceCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ReportAddCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ReportDeleteCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ReportExamplesCommand(), CommandLane.EXCLUSIVE);
        registry.register(new ReportListCommand(), CommandLane.READ);
        registry.register(new ReportRunCommand(), CommandLane.READ);
        registry.register(new SearchCommand(), CommandLane.READ);
        registry.register(new SetModeCommand(), CommandLane.READ);
        registry.register(new StatusCommand(), CommandLane.READ);
        registry.register(new VerifyCommand(), CommandLane.EXCLUSIVE);
        registry.register(new VersionCommand(), CommandLane.READ);
        registry.register(new WriteConfigCommand(), CommandLane.EXCLUSIVE);
    }
}
