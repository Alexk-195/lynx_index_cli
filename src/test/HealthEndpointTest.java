// @file_purpose Ticket 3320 tests: GET /health (token rule, 200/503 by Meilisearch reachability, cached 1 s probe, no blocking) and status --json
// @keywords HealthEndpointTest /health GET loopback bearer token 503 degraded fake Meilisearch probe cache scheduler gate StatusJson status json
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Needs no live Meilisearch: a fake one (JDK HttpServer) or a closed port stands in. */
public class HealthEndpointTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;
    private LynxIndexHttpMcpServer server;
    private HttpServer fakeMeili;
    private final AtomicInteger meiliHits = new AtomicInteger();
    private volatile long meiliDelayMs;
    private HttpClient http;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().mcp_http_enabled = "True";
        cli.getConfig().mcp_http_bind_address = "127.0.0.1";
        cli.getConfig().mcp_http_auth_token = "None";
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // closed port = Meilisearch down
        http = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        if (fakeMeili != null) fakeMeili.stop(0);
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private void startFakeMeili() throws Exception {
        fakeMeili = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        fakeMeili.createContext("/", ex -> {
            meiliHits.incrementAndGet();
            try { if (meiliDelayMs > 0) Thread.sleep(meiliDelayMs); } catch (InterruptedException ignored) { }
            byte[] b = "{\"status\":\"available\"}".getBytes(StandardCharsets.UTF_8);
            try {
                ex.sendResponseHeaders(200, b.length);
                ex.getResponseBody().write(b);
            } catch (java.io.IOException ignored) { }
            ex.close();
        });
        fakeMeili.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r); t.setDaemon(true); return t; }));
        fakeMeili.start();
        cli.getConfig().meili_host = "http://127.0.0.1:" + fakeMeili.getAddress().getPort();
    }

    private void startServer(String bind, String token) throws Exception {
        cli.getConfig().mcp_http_bind_address = bind;
        cli.getConfig().mcp_http_auth_token = token;
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);
    }

    private HttpResponse<String> get(String authHeader, String origin) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health")).GET();
        if (authHeader != null) b.header("Authorization", authHeader);
        if (origin != null) b.header("Origin", origin);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> mcp(String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void health_meiliUp_is200WithFacts_andNeedsNoTokenOnLoopback() throws Exception {
        startFakeMeili();
        startServer("127.0.0.1", "secret"); // token configured, loopback bind: still no token needed
        HttpResponse<String> r = get(null, null);
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        JsonNode j = MAPPER.readTree(r.body());
        assertEquals("ok", j.get("state").asText());
        assertEquals(LynxIndexCLI.VERSION, j.get("app_version").asText());
        assertEquals(DatabaseSchema.SCHEMA_VERSION, j.get("schema_version").asInt());
        assertTrue(j.get("uptime_seconds").asLong() >= 0);
        assertTrue(j.get("meilisearch").get("reachable").asBoolean());
        assertEquals(0, j.get("scheduler").get("running").asInt());
        assertEquals(0, j.get("scheduler").get("pending").asInt());
        assertEquals(0, j.get("scheduler").get("shed").asInt());
        assertTrue(j.get("gate").has("active_readers"));
        assertFalse(j.get("gate").get("writer_active").asBoolean());
    }

    @Test
    void health_nonLoopbackBind_needsTheMcpToken() throws Exception {
        startFakeMeili();
        startServer("0.0.0.0", "secret");
        assertEquals(401, get(null, null).statusCode());
        assertEquals(401, get("Bearer wrong", null).statusCode());
        assertEquals(200, get("Bearer secret", null).statusCode());
    }

    @Test
    void health_nonLoopbackBindWithoutConfiguredToken_followsTheMcpRule() throws Exception {
        startFakeMeili();
        startServer("0.0.0.0", "None");
        assertEquals(200, get(null, null).statusCode());
    }

    @Test
    void health_meiliDown_is503Degraded() throws Exception {
        startServer("127.0.0.1", "None");
        HttpResponse<String> r = get(null, null);
        assertEquals(503, r.statusCode());
        JsonNode j = MAPPER.readTree(r.body());
        assertEquals("degraded", j.get("state").asText());
        assertFalse(j.get("meilisearch").get("reachable").asBoolean());
    }

    @Test
    void health_isNotAnMcpTool_andOtherMethodsAndForeignOriginAreRefused() throws Exception {
        startFakeMeili();
        startServer("127.0.0.1", "None");
        HttpResponse<String> list = mcp("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}");
        assertFalse(list.body().contains("\"health\""), "health must not be a tool");
        HttpResponse<String> post = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, post.statusCode());
        assertEquals(403, get(null, "http://evil.example").statusCode());
        assertEquals(200, get(null, "http://localhost:3000").statusCode());
    }

    @Test
    void health_cachesTheMeiliProbe() throws Exception {
        startFakeMeili();
        startServer("127.0.0.1", "None");
        for (int i = 0; i < 5; i++) assertEquals(200, get(null, null).statusCode());
        assertEquals(1, meiliHits.get(), "five /health calls inside the cache time make one probe");
    }

    @Test
    void health_slowMeili_isCutOffAtOneSecond_andNeverBlocksToolCalls() throws Exception {
        startFakeMeili();
        meiliDelayMs = 6000;
        startServer("127.0.0.1", "None");
        long t0 = System.nanoTime();
        var slow = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return get(null, null); } catch (Exception e) { throw new RuntimeException(e); }
        });
        Thread.sleep(200); // the probe is hanging now
        long p0 = System.nanoTime();
        HttpResponse<String> ping = mcp("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}");
        HttpResponse<String> ver = mcp("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"version\",\"arguments\":{}}}");
        long toolMs = (System.nanoTime() - p0) / 1_000_000;
        assertEquals(200, ping.statusCode());
        assertEquals(200, ver.statusCode());
        assertTrue(toolMs < 800, "tool calls must not wait for the probe, took " + toolMs + " ms");
        HttpResponse<String> r = slow.get(5, java.util.concurrent.TimeUnit.SECONDS);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(503, r.statusCode());
        assertTrue(ms < 2500, "probe must be cut off near 1 s, took " + ms + " ms");
        long c0 = System.nanoTime();
        assertEquals(503, get(null, null).statusCode());
        assertTrue((System.nanoTime() - c0) / 1_000_000 < 500, "second call is served from the cache");
    }

    @Test
    void statusJson_isOneJsonLineWithTheFacts_andTextStatusIsUnchanged() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(out, true, StandardCharsets.UTF_8), false);
        cli.dispatch(console, PN.status + " --json true");
        String text = out.toString(StandardCharsets.UTF_8).trim();
        JsonNode j = MAPPER.readTree(text);
        assertEquals(LynxIndexCLI.VERSION, j.get("app_version").asText());
        assertEquals(DatabaseSchema.SCHEMA_VERSION, j.get("database").get("schema_version").asInt());
        assertTrue(j.get("checks").get("items").isArray());
        assertFalse(j.get("meilisearch").get("reachable").asBoolean());
        assertTrue(j.get("auto_refresh").has("enabled"));
        assertFalse(j.get("ok").asBoolean(), "Meilisearch is down, so the checks fail");
        assertEquals(1, cli.getExitCode());

        out.reset();
        cli.dispatch(console, PN.status);
        String plain = out.toString(StandardCharsets.UTF_8);
        assertTrue(plain.contains("Database :"), plain);
        assertFalse(plain.trim().startsWith("{"), plain);
    }
}
