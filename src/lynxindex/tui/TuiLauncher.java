// @file_purpose Default front end launcher: starts the shared AppRuntime, wires all TUI views (Search, Sources, MCP log, Help, Tasks) and runs the full-screen TuiApp until exit
// @keywords TuiLauncher runDefault AppRuntime mcpIfEnabledInConfig autoRefresh SourcesView McpLogView HelpView TasksView ShellStatus openSystem LynxIndexCLI
package lynxindex.tui;

import lynxindex.AppRuntime;

import java.util.Map;

/** Wires and launches the full-screen TUI on the system terminal. */
public final class TuiLauncher {

    private TuiLauncher() {
    }

    /**
     * The default front end (ticket 1968), called by {@code LynxIndexCLI.main} on a TTY without a
     * command: starts the shared {@link AppRuntime} (HTTP MCP iff {@code mcp_http_enabled=True} in the
     * config), wires all views and runs the TUI until exit. The status bar shows the MCP port.
     *
     * @param configPath explicit config file or {@code null} for the default lookup
     * @return the process exit code
     */
    public static int runDefault(String configPath, boolean autoRefresh) throws Exception {
        AppRuntime runtime = null;
        try {
            AppRuntime.Options ro = new AppRuntime.Options();
            ro.configPath = configPath;
            ro.autoRefresh = autoRefresh;
            ro.mcpIfEnabledInConfig = true;
            runtime = new AppRuntime(ro);
            runtime.start();
            TuiApp.Options o = TuiApp.Options.fromConfig(runtime.getConfig());
            SearchView search = SearchView.create(runtime.getCli(), o);
            SourcesView sources = new SourcesView(new SourcesModel.DbLoader(runtime.getConfig()), search::prefill);
            o.status = ShellStatus.fromRuntime(runtime, sources::sourceCount);
            o.views = Map.of(ViewId.SEARCH, search, ViewId.SOURCES, sources,
                ViewId.MCP_LOG, new McpLogView(runtime.getEventBus()),
                ViewId.HELP, new HelpView(o.keys, PlaceholderView.defaultHelp(), PlaceholderView.defaultHelpList(),
                    HelpView.McpInfo.fromRuntime(runtime)),
                ViewId.TASKS, TasksView.fromRuntime(runtime));
            TuiApp.openSystem(o).run();
            return 0;
        } finally {
            if (runtime != null) runtime.close();
        }
    }
}
