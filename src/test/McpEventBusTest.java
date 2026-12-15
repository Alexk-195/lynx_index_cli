// @file_purpose Ticket 1983 integration tests: a real HTTP MCP tool call produces an EventBus McpCall event with correct tool, client and duration, scheduler state events, shed calls as errors, and no auth token or API key in any event
// @keywords McpEventBusTest EventBus McpCall RequestStateChange HTTP MCP durationMs User-Agent mcp_http_auth_token Bearer 503 AppRuntime LogHandler
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

public class McpEventBusTest {

    private static final String TOKEN = "test-bearer-token-1983-SECRET";

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;
    private LynxIndexHttpMcpServer server;
    private HttpClient http;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1";
        cli.getConfig().mcp_http_enabled = "True";
        cli.getConfig().mcp_http_bind_address = "127.0.0.1";
        cli.getConfig().mcp_http_auth_token = TOKEN; // set after initialize: the server registers it
        cli.setConsole(new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), false));
        http = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private void startServer(String maxPending) throws Exception {
        cli.getConfig().mcp_http_max_pending_requests = maxPending;
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);
    }

    private HttpRequest post(String tool, String argsJson) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + tool + "\",\"arguments\":" + argsJson + "}}";
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + TOKEN)
            .header("User-Agent", "event-bus-test/1.0")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    }

    private static void waitUntil(String what, BooleanSupplier cond) throws InterruptedException {
        TestWait.waitUntil(what, cond, 20, 2);
    }

    private static void assertNoSecret(List<EventBus.Event> events) {
        for (EventBus.Event e : events) assertFalse(e.toString().contains(TOKEN), e.toString());
    }

    @Test
    void realMcpCall_producesEventWithToolClientAndDuration() throws Exception {
        startServer("16");
        EventBus.Subscription sub = cli.getEventBus().subscribe();
        long holdMs = 300;
        long t0 = System.nanoTime();
        CompletableFuture<HttpResponse<String>> f;
        // Hold a write chunk so the call measurably waits: its duration must cover the wait.
        Database.acquireWrite();
        try {
            f = http.sendAsync(post("find_files", "{\"name\":\"needle " + TOKEN + "\"}"), HttpResponse.BodyHandlers.ofString());
            waitUntil("MCP call in flight", () -> server.getPendingCount() == 1);
            Thread.sleep(holdMs);
        } finally {
            Database.releaseWrite();
        }
        HttpResponse<String> resp = f.get(20, TimeUnit.SECONDS);
        long clientMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertEquals(200, resp.statusCode(), resp.body());

        EventBus.McpCall ev = null;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1); // "within a second"
        while (ev == null && System.nanoTime() < deadline) {
            EventBus.Event e = sub.poll(50);
            if (e instanceof EventBus.McpCall c) ev = c;
        }
        assertNotNull(ev, "MCP call event within a second");
        assertEquals("find_files", ev.tool());
        assertTrue(ev.ok(), ev.toString());
        assertNull(ev.error());
        assertTrue(ev.durationMs() >= holdMs, "duration " + ev.durationMs() + " covers the " + holdMs + " ms wait");
        assertTrue(ev.durationMs() <= clientMs, "duration " + ev.durationMs() + " <= client time " + clientMs);
        assertTrue(ev.client().startsWith("event-bus-test/1.0 (127.0.0.1)"), ev.client());
        assertTrue(ev.argsSummary().startsWith("name=\"needle " + EventBus.REDACTED), ev.argsSummary());

        // the scheduler request of the call: QUEUED -> RUNNING -> DONE, origin MCP
        waitUntil("request DONE event", () -> cli.getEventBus().snapshot().stream().anyMatch(e ->
            e instanceof EventBus.RequestStateChange c && c.origin() == RequestScheduler.Origin.MCP
                && c.to() == RequestScheduler.State.DONE));
        List<EventBus.Event> all = cli.getEventBus().snapshot();
        assertTrue(all.stream().anyMatch(e -> e instanceof EventBus.RequestStateChange c
            && c.to() == RequestScheduler.State.RUNNING && c.commandLine().startsWith("find_files")));
        assertNoSecret(all);
        sub.close();
    }

    @Test
    void toolErrorAndShedCall_areErrorEvents() throws Exception {
        startServer("1");
        // unknown tool: an error result
        HttpResponse<String> r = http.send(post("no_such_tool", "{}"), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        waitUntil("unknown-tool event", () -> cli.getEventBus().snapshot().stream()
            .anyMatch(e -> e instanceof EventBus.McpCall c && c.tool().equals("no_such_tool")));

        // shed call: still an event, marked as an error
        CompletableFuture<HttpResponse<String>> first;
        Database.acquireWrite();
        try {
            first = http.sendAsync(post("list_sources", "{}"), HttpResponse.BodyHandlers.ofString());
            waitUntil("first call in flight", () -> server.getPendingCount() == 1);
            assertEquals(503, http.send(post("find_files", "{\"name\":\"x\"}"), HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            Database.releaseWrite();
        }
        assertEquals(200, first.get(20, TimeUnit.SECONDS).statusCode());
        waitUntil("list_sources event", () -> cli.getEventBus().snapshot().stream()
            .anyMatch(e -> e instanceof EventBus.McpCall c && c.tool().equals("list_sources")));

        List<EventBus.Event> all = cli.getEventBus().snapshot();
        EventBus.McpCall unknown = find(all, "no_such_tool");
        assertFalse(unknown.ok());
        assertTrue(unknown.error().startsWith("Error:"), unknown.error());
        EventBus.McpCall shed = find(all, "find_files");
        assertFalse(shed.ok());
        assertEquals(RequestScheduler.BUSY_MESSAGE, shed.error());
        assertTrue(find(all, "list_sources").ok());
        assertNoSecret(all);
    }

    @Test
    void appRuntime_surfacesWarningsOnItsBus_redacted() throws Exception {
        cli.close();
        cli = null;
        Database.close();
        Path db = tempDir.resolve("rt.db");
        Path cfg = tempDir.resolve("config.json");
        java.nio.file.Files.writeString(cfg, "{\n  \"database_name\": \"" + db + "\",\n"
            + "  \"mcp_http_enabled\": \"False\",\n  \"mcp_http_auth_token\": \"None\",\n"
            + "  \"auto_refresh_enabled\": \"False\"\n}\n");
        AppRuntime.Options o = new AppRuntime.Options();
        o.configPath = cfg.toString();
        o.databasePath = db.toString();
        try (AppRuntime rt = new AppRuntime(o)) {
            rt.start();
            rt.getEventBus().registerSecret(TOKEN);
            Logger.getLogger("lynxindex.mcp_event_bus_test").warning("leaked " + TOKEN + " here");
            List<EventBus.Event> all = rt.getEventBus().snapshot();
            EventBus.LogLine line = all.stream().filter(e -> e instanceof EventBus.LogLine)
                .map(e -> (EventBus.LogLine) e).filter(l -> l.logger().equals("lynxindex.mcp_event_bus_test"))
                .findFirst().orElseThrow();
            assertEquals("leaked " + EventBus.REDACTED + " here", line.message());
            assertNoSecret(all);
        }
    }

    private static EventBus.McpCall find(List<EventBus.Event> all, String tool) {
        return all.stream().filter(e -> e instanceof EventBus.McpCall c && c.tool().equals(tool))
            .map(e -> (EventBus.McpCall) e).findFirst().orElseThrow(() -> new AssertionError("no event for " + tool));
    }
}
