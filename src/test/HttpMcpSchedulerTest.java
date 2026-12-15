// @file_purpose Ticket 1982 tests: HTTP MCP tool calls as scheduler requests, one load-shedding mechanism (503), own MCP console settings, MCP search answered within one write chunk during a prompt refresh
// @keywords HttpMcpSchedulerTest mcp_http_max_pending_requests setOriginLimit 503 server busy retry later newMcpConsole PLAIN colours maxReaderWaitChunks Origin.PROMPT refresh read lane
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HTTP MCP through the request scheduler (ticket 1982). Meilisearch points at a closed port: the
 * SQLite side is what the scheduler and the DB gate govern.
 */
public class HttpMcpSchedulerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private Path corpus;
    private LynxIndexCLI cli;
    private ByteArrayOutputStream baseOut;
    private LynxIndexHttpMcpServer server;
    private HttpClient http;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        corpus = tempDir.resolve("corpus");
        Files.createDirectories(corpus);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable: no Meili work
        cli.getConfig().mcp_http_enabled = "True";
        cli.getConfig().mcp_http_bind_address = "127.0.0.1";
        cli.getConfig().mcp_http_auth_token = "None";
        // The shared console keeps the prompt's settings: DEFAULT mode with colours. MCP must
        // not depend on them (nor switch them).
        baseOut = new ByteArrayOutputStream();
        cli.setConsole(new ConsoleOutput(new PrintStream(baseOut, true, StandardCharsets.UTF_8), true));
        http = HttpClient.newHttpClient();
        Database.gate().resetStats();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private void startServer(String maxPending) throws Exception {
        if (server != null) server.close();
        cli.getConfig().mcp_http_max_pending_requests = maxPending;
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    private HttpRequest post(String body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    }

    private static String toolCall(int id, String tool, String argsJson) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\""
            + tool + "\",\"arguments\":" + argsJson + "}}";
    }

    private HttpResponse<String> call(String tool, String argsJson) throws Exception {
        return http.send(post(toolCall(1, tool, argsJson)), HttpResponse.BodyHandlers.ofString());
    }

    private CompletableFuture<HttpResponse<String>> callAsync(String tool, String argsJson) {
        return http.sendAsync(post(toolCall(1, tool, argsJson)), HttpResponse.BodyHandlers.ofString());
    }

    private static String text(HttpResponse<String> resp) throws Exception {
        return MAPPER.readTree(resp.body()).path("result").path("content").get(0).path("text").asText();
    }

    private static void assertBusy(HttpResponse<String> resp) throws Exception {
        assertEquals(503, resp.statusCode(), resp.body());
        JsonNode r = MAPPER.readTree(resp.body());
        assertEquals("2.0", r.path("jsonrpc").asText());
        assertTrue(r.path("id").isNull(), resp.body());
        assertEquals(-32000, r.path("error").path("code").asInt());
        assertEquals("server busy, retry later", r.path("error").path("message").asText());
    }

    private static void waitUntil(String what, BooleanSupplier cond) throws InterruptedException {
        TestWait.waitUntil(what, cond);
    }

    private void makeCorpus(int files, int lines) throws Exception {
        for (int i = 0; i < files; i++) {
            Path dir = corpus.resolve("d" + (i % 10));
            Files.createDirectories(dir);
            StringBuilder sb = new StringBuilder();
            for (int l = 0; l < lines; l++) {
                sb.append("int file_").append(i).append("_line_").append(l)
                  .append(" = 1; // padding padding padding padding\n");
            }
            Files.writeString(dir.resolve("file_" + i + ".c"), sb.toString());
        }
    }

    private void indexSmallSource() throws Exception {
        makeCorpus(3, 5);
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT,
            "refresh --dir " + corpus + " --source alpha");
        assertTrue(r.await(60_000));
        assertEquals(RequestScheduler.State.DONE, r.state(), r.output().text());
    }

    // ---------------------------------------------------------------------
    // load-shedding: one mechanism, one HTTP error
    // ---------------------------------------------------------------------

    @Test
    @org.junit.jupiter.api.Tag("serial") // timing threshold: runs alone after the parallel phase (ticket 3360)
    void maxPending_shedsViaSchedulerWith503_andPingIsNotShed() throws Exception {
        startServer("1");
        Database.acquireWrite(); // a write chunk: the MCP read blocks on the gate, RUNNING
        CompletableFuture<HttpResponse<String>> first;
        try {
            first = callAsync("list_sources", "{}");
            waitUntil("first MCP call in flight", () -> server.getPendingCount() == 1);
            // the pending counter rises before the scheduler lists the request as running (a cold JVM loses this race)
            waitUntil("first MCP call running in the scheduler", () -> cli.getRequestScheduler().running().stream()
                .anyMatch(r -> r.origin() == RequestScheduler.Origin.MCP));
            RequestScheduler.Request inFlight = cli.getRequestScheduler().running().stream()
                .filter(r -> r.origin() == RequestScheduler.Origin.MCP).findFirst().orElseThrow();
            assertEquals(CommandLane.READ, inFlight.lane());
            assertEquals("list_sources", inFlight.commandLine());

            assertBusy(call("find_files", "{\"name\":\"x\"}"));
            // protocol messages run no command and are never shed
            HttpResponse<String> ping = http.send(post("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\"}"),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ping.statusCode(), ping.body());
        } finally {
            Database.releaseWrite();
        }
        HttpResponse<String> ok = first.get(20, TimeUnit.SECONDS);
        assertEquals(200, ok.statusCode());
        assertFalse(MAPPER.readTree(ok.body()).path("result").path("isError").asBoolean(), ok.body());
        waitUntil("MCP request finished", () -> server.getPendingCount() == 0);
        assertEquals(200, call("list_sources", "{}").statusCode(), "room again after the call finished");
    }

    @Test
    @org.junit.jupiter.api.Tag("serial") // timing threshold: runs alone after the parallel phase (ticket 3360)
    void fullReadLaneQueue_answersTheSame503() throws Exception {
        startServer("0"); // MCP cap off: only the scheduler's lane bound applies
        RequestScheduler rs = cli.getRequestScheduler();
        int fill = rs.options().readThreads() + rs.options().maxQueuedReads();
        List<RequestScheduler.Request> prompt = new ArrayList<>();
        Database.acquireWrite();
        try {
            for (int i = 0; i < fill; i++) prompt.add(cli.submit(RequestScheduler.Origin.PROMPT, "list_sources"));
            waitUntil("read lane full", () -> rs.queued(CommandLane.READ).size() == rs.options().maxQueuedReads());
            assertBusy(call("list_sources", "{}"));
        } finally {
            Database.releaseWrite();
        }
        for (RequestScheduler.Request r : prompt) assertTrue(r.await(20_000));
        assertEquals(200, call("list_sources", "{}").statusCode());
    }

    // ---------------------------------------------------------------------
    // MCP console settings
    // ---------------------------------------------------------------------

    @Test
    void mcpOutputIsPlainWithoutColours_andSharedConsoleIsUntouched() throws Exception {
        indexSmallSource();
        startServer("16");
        ConsoleOutput base = cli.getConsole();
        assertEquals(ConsoleOutput.OutputMode.DEFAULT, base.getOutputMode());
        assertTrue(base.areColorsEnabled());

        String withDefaultBase = text(call("list_sources", "{\"detailed\":true}"));
        assertTrue(withDefaultBase.contains("alpha"), withDefaultBase);
        assertFalse(withDefaultBase.contains("\u001b["), "no ANSI escapes in MCP output: " + withDefaultBase);
        assertEquals(ConsoleOutput.OutputMode.DEFAULT, base.getOutputMode(), "shared console mode unchanged");
        assertTrue(base.areColorsEnabled(), "shared console colours unchanged");

        // Same answer whatever the shared console is set to: MCP has its own settings.
        base.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        base.setColorsEnabled(false);
        String withPlainBase = text(call("list_sources", "{\"detailed\":true}"));
        assertEquals(withPlainBase, withDefaultBase);
        assertEquals("", baseOut.toString(StandardCharsets.UTF_8), "nothing leaked to the shared console");
    }

    // ---------------------------------------------------------------------
    // MCP search during a prompt-origin refresh
    // ---------------------------------------------------------------------

    /**
     * A refresh submitted from the prompt (origin PROMPT, exclusive lane, chunked) runs while MCP
     * clients search over HTTP: every call is answered while the refresh is still running, as an
     * MCP read-lane scheduler request, and no read waits for more than one write chunk.
     */
    @Test
    void mcpSearch_returnsWithinOneWriteChunk_whilePromptRefreshRuns() throws Exception {
        makeCorpus(1500, 40);
        startServer("16");
        List<String> mcpSeen = Collections.synchronizedList(new ArrayList<>());
        cli.getRequestScheduler().addListener((r, from, to) -> {
            if (r.origin() == RequestScheduler.Origin.MCP && to.isFinished()) {
                mcpSeen.add(r.lane() + " " + r.commandLine().split(" ")[0] + " " + to);
            }
        });
        long chunks0 = Database.gate().snapshot().writeChunks();
        RequestScheduler.Request refresh = cli.submit(RequestScheduler.Origin.PROMPT,
            "refresh --dir " + corpus + " --source big");
        waitUntil("refresh writing", () -> Database.gate().snapshot().writeChunks() >= chunks0 + 3);

        AtomicInteger during = new AtomicInteger();
        AtomicBoolean failed = new AtomicBoolean();
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        List<Long> latencyMs = Collections.synchronizedList(new ArrayList<>());
        int n = 0;
        while (!refresh.state().isFinished()) {
            String tool = (n++ % 2 == 0) ? "find_files" : "search";
            String args = tool.equals("find_files") ? "{\"name\":\"file_1\",\"source\":\"big\"}"
                                                    : "{\"query\":\"file_1_line_3\",\"source\":\"big\"}";
            long t0 = System.nanoTime();
            HttpResponse<String> resp = call(tool, args);
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            boolean stillRunning = !refresh.state().isFinished();
            latencyMs.add(ms);
            if (resp.statusCode() != 200) {
                failed.set(true);
                failures.add(resp.statusCode() + " " + resp.body());
            } else if (tool.equals("find_files") && text(resp).startsWith("Error:")) {
                failed.set(true);
                failures.add(resp.body());
            }
            if (stillRunning) during.incrementAndGet();
            Thread.sleep(3); // a client thinks between calls (readers win; see DESIGN.md §9b)
        }
        assertTrue(refresh.await(120_000));
        assertEquals(RequestScheduler.State.DONE, refresh.state(), refresh.output().text());
        assertFalse(failed.get(), "every MCP call answered: " + failures);
        assertTrue(during.get() >= 5, "MCP calls answered while the refresh ran: " + during.get());

        DbGate.GateStats s = Database.gate().snapshot();
        assertTrue(s.maxReaderWaitChunks() <= 1, "an MCP read waited for " + s.maxReaderWaitChunks() + " write chunks");
        List<Long> sorted = new ArrayList<>(latencyMs);
        Collections.sort(sorted);
        long p99 = sorted.get((int) Math.floor(0.99 * (sorted.size() - 1)));
        System.err.println("[1982 http mcp] n=" + sorted.size() + " during=" + during.get() + " p99=" + p99
            + "ms max=" + sorted.get(sorted.size() - 1) + "ms maxChunkHold=" + s.maxWriteHoldMs() + "ms");
        assertTrue(p99 < 1_000, "p99 MCP latency " + p99 + " ms during the refresh");

        waitUntil("MCP events delivered", () -> mcpSeen.size() >= during.get());
        assertTrue(mcpSeen.contains("READ find_files DONE"), mcpSeen.toString());
        assertTrue(mcpSeen.contains("READ search DONE"), mcpSeen.toString());
    }
}
