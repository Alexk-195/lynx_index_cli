// @file_purpose Tests for AppRuntime (ticket 1963): start/stop on a temp DB, one connection, MCP reads while a long background refresh runs, concurrent dispatch, shutdown order
// @keywords AppRuntime start close shutdown order wal single connection concurrent MCP find_files list_sources background refresh dispatchLock getConsole headless
import lynxindex.*;
import lynxindex.commands.Command;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

public class AppRuntimeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private AppRuntime runtime;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @AfterEach
    void tearDown() {
        if (runtime != null) runtime.close();
        if (Database.isInitialized()) Database.close();
    }

    private Path dbPath() {
        return tempDir.resolve("runtime.db");
    }

    /** Explicit throw-away config, so a local configuration.json cannot change the outcome. */
    private AppRuntime.Options options(boolean mcp) throws Exception {
        Path cfg = tempDir.resolve("config.json");
        Files.writeString(cfg, "{\n  \"database_name\": \"" + dbPath() + "\",\n"
            + "  \"mcp_http_enabled\": \"False\",\n  \"mcp_http_auth_token\": \"None\",\n"
            + "  \"auto_refresh_enabled\": \"False\"\n}\n");
        AppRuntime.Options o = new AppRuntime.Options();
        o.configPath = cfg.toString();
        o.databasePath = dbPath().toString();
        o.mcp = mcp;
        o.mcpPort = 0;
        o.mcpBindAddress = "127.0.0.1";
        return o;
    }

    private AppRuntime startRuntime(AppRuntime.Options o) throws Exception {
        runtime = new AppRuntime(o);
        runtime.start();
        if (o.mcp) runtime.getConfig().mcp_http_auth_token = "None";
        return runtime;
    }

    private HttpResponse<String> callTool(String tool, String argsJson) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
            + "\",\"arguments\":" + argsJson + "}}";
        HttpRequest req = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + runtime.getMcpServer().getPort() + "/mcp"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private static String toolText(HttpResponse<String> resp) throws Exception {
        JsonNode root = MAPPER.readTree(resp.body());
        assertFalse(root.has("error"), "unexpected JSON-RPC error: " + resp.body());
        return root.path("result").path("content").path(0).path("text").asText();
    }

    private static void setObserver(AppRuntime rt, Consumer<String> observer) throws Exception {
        Method m = AppRuntime.class.getDeclaredMethod("setShutdownObserver", Consumer.class);
        m.setAccessible(true);
        m.invoke(rt, observer);
    }

    private static void exec(String sql) throws Exception {
        Database.acquireGate();
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute(sql);
        } finally {
            Database.releaseGate();
        }
    }

    // =========================================================================
    // Lifecycle
    // =========================================================================

    @Test
    void startAndClose_ownsTheOneConnectionAndLeavesNoWal() throws Exception {
        startRuntime(options(false));
        assertTrue(Database.isInitialized());
        assertEquals(dbPath().toString(), Database.getPath());
        assertSame(Database.getConnection(), Database.getConnection(), "one shared connection");
        assertNotNull(runtime.getRunner());
        assertNull(runtime.getMcpServer());
        assertNull(runtime.getAutoRefreshScheduler(), "auto-refresh off by default");

        exec("CREATE TABLE runtime_probe(x INTEGER)");
        exec("INSERT INTO runtime_probe VALUES (42)");

        runtime.close();
        assertTrue(runtime.isClosed());
        assertFalse(Database.isInitialized(), "close releases the connection");
        Path wal = Path.of(dbPath() + "-wal");
        assertTrue(!Files.exists(wal) || Files.size(wal) == 0, "WAL folded back into the database file");

        // Data is durable and the file is not locked: a fresh connection reads it back.
        Database.initialize(new LynxIndexConfiguration(), dbPath().toString());
        try (Statement st = Database.getConnection().createStatement();
             ResultSet rs = st.executeQuery("SELECT x FROM runtime_probe")) {
            assertTrue(rs.next());
            assertEquals(42, rs.getInt(1));
        }
    }

    @Test
    void start_refusesWhenDatabaseAlreadyOpen() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("other.db").toString());
        Connection existing = Database.getConnection();
        AppRuntime rt = new AppRuntime(options(false));
        IllegalStateException e = assertThrows(IllegalStateException.class, rt::start);
        assertTrue(e.getMessage().contains("already open"), e.getMessage());
        assertSame(existing, Database.getConnection(), "existing connection untouched");
    }

    @Test
    void closeIsIdempotent_andStartTwiceFails() throws Exception {
        startRuntime(options(false));
        assertThrows(IllegalStateException.class, runtime::start);
        runtime.close();
        runtime.close();
        assertFalse(Database.isInitialized());
        AppRuntime unstarted = new AppRuntime(options(false));
        assertThrows(IllegalStateException.class, unstarted::getCli);
    }

    @Test
    void mcpRequiredInConfig_refusesAndCleansUp() throws Exception {
        AppRuntime.Options o = options(true);
        o.requireMcpEnabledInConfig = true;
        AppRuntime rt = new AppRuntime(o);
        try {
            IllegalStateException e = assertThrows(IllegalStateException.class, rt::start);
            assertTrue(e.getMessage().contains("mcp_http_enabled"), e.getMessage());
            assertFalse(Database.isInitialized(), "failed start closes the connection again");
        } finally {
            rt.close();
        }
    }

    @Test
    void headlessMcp_servesToolsOnTheSharedConnection() throws Exception {
        startRuntime(options(true));
        assertTrue(runtime.getMcpServer().getPort() > 0);
        HttpResponse<String> resp = callTool("list_sources", "{}");
        assertEquals(200, resp.statusCode());
        toolText(resp);
        assertTrue(Database.isInitialized());
    }

    // =========================================================================
    // Concurrency
    // =========================================================================

    /**
     * A long background job (the way refresh / auto-refresh run: one gated DB unit at a time)
     * is parked half-way; MCP reads issued meanwhile must complete instead of waiting for it.
     */
    @Test
    void mcpSearch_staysResponsiveWhileLongRefreshRuns() throws Exception {
        startRuntime(options(true));
        exec("CREATE TABLE refresh_probe(i INTEGER)");

        CountDownLatch midway = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger units = new AtomicInteger();
        BackgroundTaskRunner.TaskHandle handle = runtime.getRunner().submit(new BackgroundTask() {
            @Override public String getName() { return "long-refresh-test"; }

            @Override public void run(LynxIndexCLI cli, Runnable checkpoint) throws Exception {
                for (int i = 0; i < 40; i++) {
                    int n = i;
                    BackgroundTaskRunner.withGate(checkpoint, () -> {
                        Database.inTransaction(() -> {
                            try (Statement st = Database.getConnection().createStatement()) {
                                st.execute("INSERT INTO refresh_probe VALUES (" + n + ")");
                            }
                        });
                        units.incrementAndGet();
                    });
                    if (i == 20) {
                        midway.countDown();
                        // Pure-IO phase of the job: no gate held, job still running.
                        assertTrue(release.await(30, TimeUnit.SECONDS));
                    }
                }
            }
        });

        assertTrue(midway.await(10, TimeUnit.SECONDS), "job reached its midpoint");
        long t0 = System.nanoTime();
        HttpResponse<String> files = callTool("find_files", "{\"name\":\"nothing_matches_here\"}");
        HttpResponse<String> sources = callTool("list_sources", "{}");
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        assertEquals(200, files.statusCode());
        assertEquals(200, sources.statusCode());
        toolText(sources);
        assertFalse(handle.isDone(), "the refresh is still running while the reads were served");
        assertTrue(ms < 5_000, "reads did not wait for the job (took " + ms + " ms)");

        release.countDown();
        assertTrue(handle.await(10_000), "job finishes after release");
        assertNull(handle.getError());
        assertEquals(40, units.get());
        Database.acquireGate();
        try (Statement st = Database.getConnection().createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM refresh_probe")) {
            rs.next();
            assertEquals(40, rs.getInt(1), "every unit committed, none lost to interleaving");
        } finally {
            Database.releaseGate();
        }
    }

    /** Prompt-style captured dispatch (TUI) and MCP calls from many threads at once. */
    @Test
    void concurrentPromptAndMcpDispatch_doNotMixOutput() throws Exception {
        startRuntime(options(true));
        LynxIndexCLI cli = runtime.getCli();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<String>> prompt = new ArrayList<>();
            List<Future<HttpResponse<String>>> mcp = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                prompt.add(pool.submit(() -> {
                    CapturedOutput sink = new CapturedOutput();
                    assertTrue(cli.dispatchCaptured("version", sink, 100));
                    return sink.text();
                }));
                mcp.add(pool.submit(() -> callTool("list_sources", "{}")));
            }
            for (Future<String> f : prompt) {
                String out = f.get(20, TimeUnit.SECONDS);
                assertTrue(out.contains(LynxIndexCLI.VERSION), out);
            }
            for (Future<HttpResponse<String>> f : mcp) {
                HttpResponse<String> r = f.get(20, TimeUnit.SECONDS);
                assertEquals(200, r.statusCode());
                assertFalse(toolText(r).contains(LynxIndexCLI.VERSION), "prompt output leaked into MCP");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void backgroundThreads_seeBaseConsoleDuringForegroundDispatch() throws Exception {
        startRuntime(options(false));
        LynxIndexCLI cli = runtime.getCli();
        ConsoleOutput base = cli.getConsole();
        BlockingCommand cmd = new BlockingCommand("blocking_runtime_test").timeout(20_000).doneText("done");
        cli.getCommandRegistry().register(cmd, CommandLane.READ);
        CapturedOutput sink = new CapturedOutput();
        Thread fg = new Thread(() -> cli.dispatchCaptured("blocking_runtime_test", sink, 80));
        fg.start();
        try {
            assertTrue(cmd.entered.await(10, TimeUnit.SECONDS));
            assertNotSame(base, cmd.seenInside, "the command prints to its captured console");
            assertSame(base, cli.getConsole(), "other threads keep the base console");
        } finally {
            cmd.release.countDown();
            fg.join(10_000);
        }
        assertEquals(List.of("done"), sink.lines());
        assertSame(base, cli.getConsole());
    }

    // =========================================================================
    // Shutdown order
    // =========================================================================

    @Test
    void close_stopsMcpThenServicesThenBackgroundWorkThenDatabase() throws Exception {
        AppRuntime.Options o = options(true);
        o.autoRefresh = true;
        o.autoRefreshTickIntervalMs = 3_600_000L; // present, never ticks during the test
        startRuntime(o);
        assertNotNull(runtime.getAutoRefreshScheduler());
        int port = runtime.getMcpServer().getPort();

        List<String> order = Collections.synchronizedList(new ArrayList<>());
        setObserver(runtime, order::add);
        runtime.registerService(() -> order.add("service-closed(db=" + Database.isInitialized() + ")"));

        CountDownLatch taskRunning = new CountDownLatch(1);
        AtomicReference<Boolean> dbOpenAtTaskEnd = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        runtime.getRunner().submit(new BackgroundTask() {
            @Override public String getName() { return "endless-test-task"; }

            @Override public void run(LynxIndexCLI cli, Runnable checkpoint) throws Exception {
                try {
                    while (true) {
                        BackgroundTaskRunner.withGate(checkpoint, () -> {
                            Database.getConnection().getAutoCommit();
                        });
                        taskRunning.countDown();
                        Thread.sleep(5);
                    }
                } catch (InterruptedException e) {
                    interrupted.set(true);
                    throw e;
                } finally {
                    dbOpenAtTaskEnd.set(Database.isInitialized());
                }
            }
        });
        assertTrue(taskRunning.await(10, TimeUnit.SECONDS));

        runtime.close();

        assertEquals(List.of("mcp", "services", "service-closed(db=true)", "auto-refresh", "requests", "tasks", "db"), order);
        assertTrue(interrupted.get(), "running background task was cancelled");
        assertEquals(Boolean.TRUE, dbOpenAtTaskEnd.get(), "task ended before the database closed");
        assertFalse(Database.isInitialized());
        assertFalse(runtime.getCli().getAutoRefreshScheduler().isRunning());
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(5))
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
        assertThrows(ConnectException.class, () -> http.send(req, HttpResponse.BodyHandlers.ofString()),
            "MCP port is closed");
    }

    @Test
    void close_letsInFlightMcpRequestFinishBeforeDatabaseCloses() throws Exception {
        startRuntime(options(true));
        LynxIndexCLI cli = runtime.getCli();
        BlockingCommand cmd = new BlockingCommand("blocking_runtime_test").timeout(20_000).doneText("done");
        // Exclusive and not chunked: it runs as one write chunk, so the MCP read queues behind
        // it on the DB gate and is in flight when shutdown starts (ticket 1975: reads no longer
        // queue behind a read-lane prompt command).
        cli.getCommandRegistry().register(cmd, CommandLane.EXCLUSIVE);
        Thread fg = new Thread(() -> cli.dispatchCaptured("blocking_runtime_test", new CapturedOutput(), 80));
        fg.start();
        assertTrue(cmd.entered.await(10, TimeUnit.SECONDS));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<?> call = pool.submit(() -> {
                try { callTool("list_sources", "{}"); } catch (Exception ignored) { }
                return null;
            });
            long deadline = System.currentTimeMillis() + 10_000;
            while (runtime.getMcpServer().getPendingCount() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(5);
            }
            assertEquals(1, runtime.getMcpServer().getPendingCount(), "MCP request is in flight");
            LynxIndexHttpMcpServer server = runtime.getMcpServer();

            List<String> order = Collections.synchronizedList(new ArrayList<>());
            setObserver(runtime, step -> {
                order.add(step + "(pending=" + server.getPendingCount() + ")");
                if (step.equals("mcp")) cmd.release.countDown(); // let the prompt command finish
            });
            runtime.close();
            call.get(10, TimeUnit.SECONDS);
            assertEquals("mcp(pending=1)", order.get(0));
            assertEquals("db(pending=0)", order.get(order.size() - 1), "the in-flight request drained before the DB closed");
        } finally {
            cmd.release.countDown();
            fg.join(10_000);
            pool.shutdownNow();
        }
    }
}
