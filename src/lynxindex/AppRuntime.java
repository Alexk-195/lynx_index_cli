// @file_purpose Shared process runtime (ticket 1963): one config, one DB connection, CLI dispatch, HTTP MCP, auto-refresh, ordered shutdown, --headless
// @keywords EventBus LogHandler AppRuntime runHeadless --headless installShutdownHook awaitShutdown shutdown order wal_checkpoint single connection HTTP MCP auto-refresh BackgroundTaskRunner registerService
package lynxindex;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Owns everything the front ends of one lynx_index process share (ticket 1963): the
 * configuration, the single {@link Database} connection, the {@link LynxIndexCLI} dispatch
 * (with its {@link BackgroundTaskRunner} and optional {@link AutoRefreshScheduler}), and the
 * optional {@link LynxIndexHttpMcpServer}. The TUI, the HTTP MCP server and auto-refresh all run
 * on top of one instance; {@code --headless} is {@link #runHeadless} (runtime + HTTP MCP, no TUI).
 *
 * <p><b>One connection per process.</b> {@link #start()} refuses to run when the database is
 * already open, so the runtime always owns the one connection, and closes it last.
 *
 * <p><b>Shutdown order</b> ({@link #close()}, idempotent): stop HTTP MCP (no new requests,
 * in-flight ones finish) → close registered services in reverse order → stop the auto-refresh
 * timer → close the {@link RequestScheduler} (queued requests cancelled, running ones asked to
 * stop at their next chunk boundary, joined) → stop the background runner (cancel and join the
 * running task) → WAL checkpoint and close the database. Threading model:
 * DESIGN.md §9b.
 */
public final class AppRuntime implements AutoCloseable {

    /** Program flag selecting headless mode in {@link LynxIndexCLI#main}. */
    public static final String HEADLESS_FLAG = "--headless";

    private static final Logger LOG = Log.get("app_runtime");

    /** Startup options. Plain mutable holder; set fields before {@link AppRuntime#start()}. */
    public static final class Options {
        /** Explicit config file ({@code null} = default lookup). */
        public String configPath;
        /** Overrides {@code database_name} from the config ({@code null} = use the config). */
        public String databasePath;
        /** Same as the {@code --auto-refresh} program flag. */
        public boolean autoRefresh;
        /** Start the HTTP MCP server. */
        public boolean mcp;
        /** Start the HTTP MCP server only when the config has {@code mcp_http_enabled=True} (TUI mode, ticket 1968). */
        public boolean mcpIfEnabledInConfig;
        /** With {@link #mcp}: refuse unless {@code mcp_http_enabled=True}; otherwise the flag enables it. */
        public boolean requireMcpEnabledInConfig;
        /** HTTP MCP port override ({@code null} = {@code mcp_http_port}; 0 = ephemeral). */
        public Integer mcpPort;
        /** HTTP MCP bind address override ({@code null} = {@code mcp_http_bind_address}). */
        public String mcpBindAddress;
        /** Test hook: auto-refresh tick period in ms ({@code null} = production 60 s). */
        public Long autoRefreshTickIntervalMs;
        /** Test hook: auto-refresh clock ({@code null} = wall clock). */
        public LongSupplier autoRefreshClock;
    }

    private final Options options;
    private final Deque<AutoCloseable> services = new ArrayDeque<>();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private Consumer<String> shutdownObserver = step -> { };

    private LynxIndexCLI cli;
    private LynxIndexHttpMcpServer mcpServer;
    /** Surfaces WARNING+ log records on the event bus while the runtime runs (ticket 1983). */
    private EventBus.LogHandler logHandler;
    private boolean started;
    private boolean closed;

    public AppRuntime(Options options) {
        this.options = options;
    }

    /**
     * Loads the config, opens the database, starts the background runner, auto-refresh (if
     * enabled) and HTTP MCP (if requested). On any failure everything started so far is closed
     * again before the exception propagates.
     *
     * @throws IllegalStateException if already started, if the database is already open in this
     *                               process, or if MCP is required but disabled in the config
     */
    public synchronized void start() throws IOException, SQLException {
        if (started) throw new IllegalStateException("AppRuntime already started");
        if (Database.isInitialized()) {
            throw new IllegalStateException("Database already open in this process (path "
                + Database.getPath() + "); the runtime must own the only connection");
        }
        started = true;
        LynxIndexCLI c = new LynxIndexCLI();
        c.initializeArgs(new String[0]);
        if (options.configPath != null) c.setConfigPath(options.configPath);
        if (options.databasePath != null) c.setDatabasePath(options.databasePath);
        if (options.autoRefresh) c.setAutoRefreshArg(true);
        if (options.autoRefreshTickIntervalMs != null) c.setAutoRefreshTickIntervalMs(options.autoRefreshTickIntervalMs);
        if (options.autoRefreshClock != null) c.setAutoRefreshClock(options.autoRefreshClock);
        this.cli = c;
        try {
            c.initializeOrThrow();
            c.getRequestScheduler(); // every front end submits through it (ticket 1974)
            logHandler = new EventBus.LogHandler(c.getEventBus()).install();
            if (options.mcp
                || (options.mcpIfEnabledInConfig && c.getConfig().get_mcp_http_enabled())) startMcp();
            GrepIndexWarmup.requestAll(c.getConfig()); // ticket 3026: background, never blocks start or grep
        } catch (IOException | SQLException | RuntimeException e) {
            close();
            throw e;
        }
        LOG.info("runtime started (version " + LynxIndexCLI.VERSION
            + (BuildInfo.current().describe() == null ? "" : ", " + BuildInfo.current().describe()) + ", database " + Database.getPath()
            + (mcpServer != null ? ", MCP port " + mcpServer.getPort() : "") + ")");
    }

    private void startMcp() throws IOException {
        LynxIndexConfiguration config = cli.getConfig();
        if (!config.get_mcp_http_enabled()) {
            if (options.requireMcpEnabledInConfig) {
                throw new IllegalStateException("Refusing to start: set mcp_http_enabled=True in config");
            }
            config.mcp_http_enabled = "True"; // the explicit flag enables it, like --auto-refresh
        }
        if (options.mcpBindAddress != null) config.mcp_http_bind_address = options.mcpBindAddress;
        int port = options.mcpPort != null ? options.mcpPort : config.get_mcp_http_port();
        LynxIndexHttpMcpServer server = new LynxIndexHttpMcpServer(cli);
        server.start(port);
        this.mcpServer = server;
    }

    /** The shared CLI dispatch (front ends run commands through it). */
    public LynxIndexCLI getCli() {
        requireStarted();
        return cli;
    }

    public LynxIndexConfiguration getConfig() {
        return getCli().getConfig();
    }

    /** The HTTP MCP server, or {@code null} when not requested. */
    public LynxIndexHttpMcpServer getMcpServer() {
        return mcpServer;
    }

    public BackgroundTaskRunner getRunner() {
        return getCli().getRunner();
    }

    /** The request scheduler all front ends and auto-refresh submit to (ticket 1974). */
    public RequestScheduler getRequestScheduler() {
        return getCli().getRequestScheduler();
    }

    /**
     * The event bus (ticket 1983): MCP call events, request state changes of the scheduler and
     * WARNING+ log lines, for the TUI's MCP log and Tasks views.
     */
    public EventBus getEventBus() {
        return getCli().getEventBus();
    }

    /** The auto-refresh timer, or {@code null} when auto-refresh is off. */
    public AutoRefreshScheduler getAutoRefreshScheduler() {
        return getCli().getAutoRefreshScheduler();
    }

    /**
     * Registers a service the runtime closes on shutdown, after HTTP MCP and before background
     * work and the database (reverse registration order). Intended for front-end services
     * (the request scheduler has its own step); a service may still use the database in its close().
     */
    public synchronized void registerService(AutoCloseable service) {
        requireStarted();
        services.push(service);
    }

    /** Test hook: receives each shutdown step name ("mcp", "services", "auto-refresh", "requests", "tasks", "db") as it runs. */
    void setShutdownObserver(Consumer<String> observer) {
        this.shutdownObserver = observer == null ? step -> { } : observer;
    }

    private void requireStarted() {
        if (cli == null) throw new IllegalStateException("AppRuntime not started");
    }

    /**
     * Ordered shutdown, see the class comment. Idempotent; each step runs even if an earlier
     * one failed (failures are logged).
     */
    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        try {
            if (mcpServer != null) {
                step("mcp", mcpServer::close);
                mcpServer = null;
            }
            step("services", () -> {
                AutoCloseable s;
                while ((s = pollService()) != null) {
                    try {
                        s.close();
                    } catch (Exception e) {
                        LOG.log(Level.WARNING, "service close failed: " + e.getMessage(), e);
                    }
                }
            });
            if (cli != null) {
                AutoRefreshScheduler scheduler = cli.getAutoRefreshScheduler();
                if (scheduler != null) step("auto-refresh", scheduler::close);
                // Cancel queued requests, let running ones stop at their next chunk boundary.
                step("requests", cli::closeRequestScheduler);
                BackgroundTaskRunner runner = cli.getRunner();
                if (runner != null) step("tasks", runner::close);
                // cli.close() repeats the two (idempotent) stops, then
                // checkpoints the WAL and closes the database.
                step("db", cli::close);
            } else if (Database.isInitialized()) {
                step("db", Database::close);
            }
            if (logHandler != null) {
                logHandler.uninstall();
                logHandler = null;
            }
            if (cli != null) cli.getEventBus().close();
        } finally {
            stopped.countDown();
        }
    }

    private synchronized AutoCloseable pollService() {
        return services.poll();
    }

    private void step(String name, Runnable action) {
        shutdownObserver.accept(name);
        try {
            action.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "shutdown step '" + name + "' failed: " + e.getMessage(), e);
        }
    }

    /** True once {@link #close()} has run. */
    public synchronized boolean isClosed() {
        return closed;
    }

    /** Blocks until {@link #close()} has completed (e.g. from the shutdown hook). */
    public void awaitShutdown() throws InterruptedException {
        stopped.await();
    }

    /**
     * Installs a JVM shutdown hook that runs {@link #close()} (Ctrl+C / SIGTERM), and tells
     * {@link Database} to leave closing the connection to it so the two hooks do not race.
     */
    public void installShutdownHook() {
        Database.setShutdownOwnedByRuntime(true);
        Runtime.getRuntime().addShutdownHook(new Thread(this::close, "app-runtime-shutdown"));
    }

    // =========================================================================
    // Headless entry
    // =========================================================================

    /**
     * {@code --headless}: start the runtime with HTTP MCP (and auto-refresh when requested),
     * then block until the process is stopped by a signal. Returns the process exit code
     * (non-zero when startup failed).
     */
    public static int runHeadless(LynxIndexConfiguration.ConfigResolution res) {
        if (res.remainingArgs.length > 0) {
            System.err.println("Error: " + HEADLESS_FLAG + " takes no command (got: "
                + String.join(" ", res.remainingArgs) + ")");
            return 1;
        }
        Options o = new Options();
        o.configPath = res.explicit ? res.path : null;
        o.autoRefresh = res.autoRefresh;
        o.mcp = true;
        AppRuntime runtime = new AppRuntime(o);
        try {
            runtime.start();
        } catch (Exception e) {
            LOG.log(Level.SEVERE, e.getMessage(), e);
            System.err.println("Fatal: " + e.getMessage());
            return 1;
        }
        // Nothing may block on stdin. MCP output has its own console settings (plain, no
        // colours: McpProtocolHandler.newMcpConsole, ticket 1982); the shared console is untouched.
        LynxIndexCLI c = runtime.getCli();
        c.setStrictNonInteractive(true);
        runtime.installShutdownHook();
        LOG.info("headless: serving HTTP MCP on " + runtime.getConfig().mcp_http_bind_address + ":"
            + runtime.getMcpServer().getPort() + " (version " + LynxIndexCLI.VERSION + ")");
        try {
            runtime.awaitShutdown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            runtime.close();
        }
        return 0;
    }
}
