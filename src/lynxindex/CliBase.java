// @file_purpose Parent class of LynxIndexCLI: shared services (config, BackgroundTaskRunner, CommandRegistry, EventBus, base console, lazy stdin reader, auto-refresh scheduler), their wiring in initializeOrThrow, shutdown in close, and the welcome banner
// @keywords CliBase initialize initializeOrThrow close printWelcome getConfig getCommandRegistry setConfigPath setDatabasePath databasePathOverride setAutoRefreshArg setAutoRefreshTickIntervalMs setAutoRefreshClock getAutoRefreshScheduler getRunner getEventBus setConsole lynx.meili_index_name registerSecretsFrom registerAllCommands shutdown order
package lynxindex;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.LongSupplier;

/**
 * Services and lifecycle of the CLI (ticket 2240, moved out of {@link LynxIndexCLI} unchanged):
 * configuration, runner, command registry, event bus, base console, lazy stdin reader and the
 * auto-refresh scheduler, built by {@link #initializeOrThrow()} and torn down by {@link #close()}.
 * {@link LynxIndexCLI} is the only subclass; it adds the arg cursor, dispatch and request submission.
 */
public abstract class CliBase {

    private CommandRegistry commandRegistry;
    /** Base console: what every thread sees outside a dispatch (background tasks, auto-refresh). */
    protected volatile ConsoleOutput console;
    /**
     * In-process event bus (ticket 1983): MCP call events, scheduler state changes and surfaced
     * log lines for the TUI's MCP log and Tasks views. No threads of its own.
     */
    private final EventBus eventBus = new EventBus();
    private String databasePathOverride;
    /** Where {@link #readStdinLine()} reads; {@code System.in} unless a test replaces it. */
    private InputStream stdin = System.in;
    /** Created on the first question that really needs stdin (most runs never ask). Never closes {@code System.in}. */
    private BufferedReader stdinReader;
    private LynxIndexConfiguration config;
    private BackgroundTaskRunner runner;
    private String configPath;
    private boolean autoRefreshArg = false;
    private long autoRefreshTickIntervalMs = AutoRefreshScheduler.DEFAULT_TICK_INTERVAL_MS;
    private LongSupplier autoRefreshClock = () -> System.currentTimeMillis() / 1000L;
    private AutoRefreshScheduler autoRefreshScheduler;

    CliBase() {
        this.console = new ConsoleOutput();
    }

    /**
     * Hook for {@link #close()}: closes the request scheduler (if created) and refuses new
     * requests; implemented by {@link LynxIndexCLI}, which owns the scheduler. Idempotent.
     */
    abstract void closeRequestScheduler();

    /** This object as the {@link LynxIndexCLI} the runner and auto-refresh scheduler are built for (the only subclass). */
    private LynxIndexCLI self() { return (LynxIndexCLI) this; }

    /**
     * Loads the configuration, opens the database (unless already open) and starts the
     * configured services. Exits the process on a missing config file or an unopenable
     * database; {@link AppRuntime} uses {@link #initializeOrThrow()} instead.
     */
    public void initialize() {
        try {
            initializeOrThrow();
        } catch (java.io.IOException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        } catch (java.sql.SQLException e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    /**
     * Like {@link #initialize()} but reports a missing config file or a database that cannot
     * be opened by throwing instead of exiting.
     */
    public void initializeOrThrow() throws java.io.IOException, java.sql.SQLException {
        this.config = LynxIndexConfiguration.loadOrDefault(null, configPath);
        // Test isolation (ticket 1680): ./run.sh test* sets -Dlynx.meili_index_name=<unique>
        // so the test JVM never touches the production index.
        String idxOverride = System.getProperty("lynx.meili_index_name");
        if (idxOverride != null && !idxOverride.isBlank()) this.config.meili_index_name = idxOverride;
        // Ticket 2985: ./run.sh test* points the test JVM at its own throw-away Meilisearch (-Dlynx.meili_host).
        String hostOverride = System.getProperty("lynx.meili_host");
        if (hostOverride != null && !hostOverride.isBlank()) this.config.meili_host = hostOverride;
        if (databasePathOverride != null) this.config.database_name = databasePathOverride;
        if (!Database.isInitialized()) {
            try {
                Database.initialize(config);
            } catch (java.sql.SQLException e) {
                throw new java.sql.SQLException("Fatal: Failed to open database '" + config.database_name + "': " + e.getMessage(), e);
            }
        }
        // Central logging (ticket 1841); never fails startup. Also covers LynxIndexHttpMcpServer,
        // which calls initialize().
        Log.init(config);
        // Ticket 3330: a bad value never stops the server (the typed accessors use the default); say so once at startup.
        // Unknown keys were already reported when the file was read.
        for (ConfigSpec.Issue issue : config.validate()) {
            if (issue.fallback() != null) Log.get("configuration").warning("config " + issue.describe());
        }
        MeiliClient.configureTaskTimeout(config.get_meili_task_timeout_minutes());
        ReadOnlySql.configureElementTimeout(config.get_database_query_timeout_seconds());
        eventBus.registerSecretsFrom(config); // never show the token or API keys in events (#1983)
        console.setPlainMaxWidth(config.get_output_max_width_plain());
        this.runner = new BackgroundTaskRunner(self());
        this.commandRegistry = new CommandRegistry(runner);
        CommandRegistrar.registerAllCommands(this.commandRegistry, config.get_database_debug_commands());

        // Program arg overrides the persisted config default; downstream code reads only
        // config.auto_refresh_enabled from here on (ticket #1595).
        if (autoRefreshArg) config.auto_refresh_enabled = "True";
        if (config.get_auto_refresh_enabled()) {
            this.autoRefreshScheduler = new AutoRefreshScheduler(self(), autoRefreshTickIntervalMs, autoRefreshClock);
            this.autoRefreshScheduler.start();
        }
    }

    public LynxIndexConfiguration getConfig() { return config; }

    /** Exposes the command registry so callers (tests, e.g.) can look up a registered
     *  command instance directly, such as to inject a test-only dependency. */
    public CommandRegistry getCommandRegistry() { return commandRegistry; }

    /** Sets the explicit configuration file path. When non-null, missing file is a fatal error. */
    public void setConfigPath(String configPath) { this.configPath = configPath; }

    /**
     * Overrides {@code database_name} from the config (used by {@link AppRuntime} and tests).
     * Must be called before {@link #initialize()}.
     */
    public void setDatabasePath(String dbPath) { this.databasePathOverride = dbPath; }

    /**
     * Sets whether the {@code --auto-refresh} program arg was given (see
     * {@link LynxIndexConfiguration.ConfigResolution#autoRefresh}). Must be called before
     * {@link #initialize()}; when true it overrides {@code config.auto_refresh_enabled} to
     * {@code "True"} after the config is loaded.
     */
    public void setAutoRefreshArg(boolean enabled) { this.autoRefreshArg = enabled; }

    /**
     * Test-only hook: injects the scheduler's tick period (and initial delay — the two are the
     * same value, see {@link AutoRefreshScheduler}) so tests never wait a real 60 s. Must be
     * called before {@link #initialize()}.
     */
    public void setAutoRefreshTickIntervalMs(long tickIntervalMs) { this.autoRefreshTickIntervalMs = tickIntervalMs; }

    /** Test-only hook: injects the scheduler's clock. Must be called before {@link #initialize()}. */
    public void setAutoRefreshClock(LongSupplier nowSecondsSupplier) { this.autoRefreshClock = nowSecondsSupplier; }

    /** The background auto-refresh scheduler, or {@code null} if {@code auto_refresh_enabled} was not True at {@link #initialize()}. */
    public AutoRefreshScheduler getAutoRefreshScheduler() { return autoRefreshScheduler; }

    /** Test hook: the stream {@link #readStdinLine()} reads instead of {@code System.in}; call before the first read. */
    public void setStdin(InputStream in) { this.stdin = in; this.stdinReader = null; }

    /** Next line of stdin, or {@code null} at end of input (closed stdin, {@code </dev/null}, cron) or on a read error. */
    protected String readStdinLine() {
        try {
            if (stdinReader == null) stdinReader = new BufferedReader(new InputStreamReader(stdin, StandardCharsets.UTF_8));
            return stdinReader.readLine();
        } catch (IOException e) {
            return null;
        }
    }

    /** Replaces the base console (see {@link LynxIndexCLI#getConsole()}). */
    public void setConsole(ConsoleOutput console) { this.console = console; }

    public BackgroundTaskRunner getRunner() { return runner; }

    /** The process's event bus (ticket 1983); always present, secrets of the loaded config registered. */
    public EventBus getEventBus() { return eventBus; }

    public void close() {
        // Stop the auto-refresh timer first so it submits no further work, then the request
        // scheduler (cancel queued requests, ask running ones to stop at their next chunk
        // boundary, join), then the runner (interrupt+join any in-flight task).
        if (autoRefreshScheduler != null) autoRefreshScheduler.close();
        closeRequestScheduler();
        GrepIndexWarmup.stop(); // ticket 3026: before the database closes
        if (runner != null) runner.close();
        // stdin is not ours: System.in stays open for the process (and for the caller of a test).
        // Checkpoint and close the database here rather than leaving it to the shutdown hook, so
        // a normally-finishing run has folded its write-ahead log back into the database file by
        // the time the process returns — background tasks are stopped above, so nothing is mid-write.
        Database.close();
    }

    /**
     * Prints the welcome banner and the compact command list, the first output of an interactive
     * front end (the line prompt and the TUI Search view, ticket 1965).
     */
    public void printWelcome(ConsoleOutput out) {
        out.println("");
        out.printBanner("    Lynx Index - Text Search Engine    ");
        out.println("");
        out.println(out.cyan("Available commands:"));
        out.print(commandRegistry.generateCompactCommandList(out));
        out.println("  " + out.bold(PN.help) + " ".repeat(Math.max(1, 35 - PN.help.length())) + "- Show all commands");
        out.println("  " + out.bold(PN.help + " <cmd>") + " ".repeat(Math.max(1, 35 - PN.help.length() - 6)) + "- Show help for command");
        out.println("  " + out.bold("exit") + " ".repeat(31) + "- Exit");
        out.println("");
    }
}
