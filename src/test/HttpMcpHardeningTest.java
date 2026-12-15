// @file_purpose Ticket 3240 tests: HTTP MCP transport hardening (body cap 413, bearer token check, Origin check 403, bounded handler pool)
// @keywords HttpMcpHardeningTest mcp_http_max_body_bytes 413 chunked Content-Length Origin 403 DNS rebinding Bearer MessageDigest bounded pool mcp_http_max_pending_requests
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Transport hardening of the HTTP MCP server (ticket 3240). Meilisearch is not needed: only protocol messages are sent. */
public class HttpMcpHardeningTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\"}";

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
        cli.getConfig().mcp_http_auth_token = "None";
        http = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private void start() throws Exception {
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);
    }

    private HttpRequest.Builder req() {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json");
    }

    private HttpResponse<String> send(HttpRequest r) throws Exception {
        return http.send(r, HttpResponse.BodyHandlers.ofString());
    }

    /** A JSON-RPC ping padded with a long string so that the body has about {@code size} bytes. */
    private static String padded(int size) {
        return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\",\"params\":{\"pad\":\"" + "x".repeat(size) + "\"}}";
    }

    private static void assertTooLarge(HttpResponse<String> resp) throws Exception {
        assertEquals(413, resp.statusCode(), resp.body());
        JsonNode r = MAPPER.readTree(resp.body());
        assertEquals("2.0", r.path("jsonrpc").asText());
        assertEquals(-32600, r.path("error").path("code").asInt());
        assertTrue(r.path("error").path("message").asText().contains("too large"), resp.body());
    }

    // ---------------------------------------------------------------------
    // body cap
    // ---------------------------------------------------------------------

    @Test
    void oversizedBody_isRejectedEarlyWith413() throws Exception {
        cli.getConfig().mcp_http_max_body_bytes = "2000";
        start();
        assertTooLarge(send(req().POST(HttpRequest.BodyPublishers.ofString(padded(5000))).build()));
        assertEquals(200, send(req().POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode(),
            "a small body still works after a rejected one");
    }

    @Test
    void oversizedChunkedBody_isRejectedWhileReadingWith413() throws Exception {
        cli.getConfig().mcp_http_max_body_bytes = "2000";
        start();
        byte[] big = padded(5000).getBytes(StandardCharsets.UTF_8);
        // a publisher with unknown length: sent chunked, no Content-Length header
        HttpRequest.BodyPublisher chunked = HttpRequest.BodyPublishers.fromPublisher(
            HttpRequest.BodyPublishers.ofByteArray(big));
        assertTooLarge(send(req().POST(chunked).build()));

        HttpRequest.BodyPublisher smallChunked = HttpRequest.BodyPublishers.fromPublisher(
            HttpRequest.BodyPublishers.ofString(PING));
        assertEquals(200, send(req().POST(smallChunked).build()).statusCode());
    }

    @Test
    void bodyExactlyAtTheCap_isAccepted_andZeroMeansUnlimited() throws Exception {
        String body = padded(500);
        int len = body.getBytes(StandardCharsets.UTF_8).length;
        cli.getConfig().mcp_http_max_body_bytes = String.valueOf(len);
        start();
        assertEquals(200, send(req().POST(HttpRequest.BodyPublishers.ofString(body)).build()).statusCode());
        server.close();

        cli.getConfig().mcp_http_max_body_bytes = String.valueOf(len - 1);
        start();
        assertTooLarge(send(req().POST(HttpRequest.BodyPublishers.ofString(body)).build()));
        server.close();

        cli.getConfig().mcp_http_max_body_bytes = "0";
        start();
        assertEquals(200, send(req().POST(HttpRequest.BodyPublishers.ofString(padded(3_000_000))).build()).statusCode());
    }

    @Test
    void defaultCapIsOneMegabyte() throws Exception {
        assertEquals("1048576", new LynxIndexConfiguration().mcp_http_max_body_bytes);
        start();
        assertEquals(200, send(req().POST(HttpRequest.BodyPublishers.ofString(padded(900_000))).build()).statusCode());
        assertTooLarge(send(req().POST(HttpRequest.BodyPublishers.ofString(padded(1_100_000))).build()));
    }

    // ---------------------------------------------------------------------
    // bearer token
    // ---------------------------------------------------------------------

    @Test
    void bearerToken_wrongRejected_rightAccepted() throws Exception {
        cli.getConfig().mcp_http_auth_token = "s3cret-t0ken";
        start();
        assertEquals(401, send(req().POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode());
        assertEquals(401, send(req().header("Authorization", "Bearer s3cret-t0kex")
            .POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode());
        assertEquals(401, send(req().header("Authorization", "Bearer s3cret-t0ken-and-more")
            .POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode());
        assertEquals(401, send(req().header("Authorization", "s3cret-t0ken")
            .POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode());
        assertEquals(200, send(req().header("Authorization", "Bearer s3cret-t0ken")
            .POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode());
    }

    // ---------------------------------------------------------------------
    // Origin
    // ---------------------------------------------------------------------

    @Test
    void origin_foreignRejectedWith403_loopbackAndAbsentAllowed() throws Exception {
        start();
        for (String bad : new String[]{"http://evil.example.com", "https://evil.example.com:8765",
                "http://localhost.evil.com", "http://127.0.0.1.evil.com", "null", "http://198.51.100.5:8765"}) {
            assertEquals(403, send(req().header("Origin", bad).POST(HttpRequest.BodyPublishers.ofString(PING)).build())
                .statusCode(), bad);
        }
        for (String good : new String[]{"http://localhost", "http://localhost:3000", "http://127.0.0.1:8765",
                "http://127.0.0.5", "http://[::1]:8080"}) {
            assertEquals(200, send(req().header("Origin", good).POST(HttpRequest.BodyPublishers.ofString(PING)).build())
                .statusCode(), good);
        }
        assertEquals(200, send(req().POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode(),
            "no Origin header (CLI clients) stays allowed");
    }

    @Test
    void origin_configuredHostIsAllowed() throws Exception {
        cli.getConfig().mcp_http_bind_address = "localhost";
        start();
        assertEquals(200, send(req().header("Origin", "http://localhost:9").POST(HttpRequest.BodyPublishers.ofString(PING)).build())
            .statusCode());
        assertEquals(403, send(req().header("Origin", "http://other.example").POST(HttpRequest.BodyPublishers.ofString(PING)).build())
            .statusCode());
    }

    // ---------------------------------------------------------------------
    // bounded pool
    // ---------------------------------------------------------------------

    @Test
    void handlerPool_isBoundedByMaxPendingRequests() throws Exception {
        cli.getConfig().mcp_http_max_pending_requests = "3";
        start();
        assertEquals(7, server.getHandlerMaxThreads(), "pending cap + 4 protocol threads");
        assertEquals(3, server.getHandlerQueueCapacity(), "queue = pending cap");

        List<CompletableFuture<HttpResponse<String>>> all = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            all.add(http.sendAsync(req().POST(HttpRequest.BodyPublishers.ofString(PING)).build(),
                HttpResponse.BodyHandlers.ofString()));
        }
        for (CompletableFuture<HttpResponse<String>> f : all) {
            try { f.get(20, TimeUnit.SECONDS); } catch (java.util.concurrent.ExecutionException ignored) { /* dropped when saturated */ }
        }
        assertTrue(server.getHandlerLargestPoolSize() <= 7, "largest pool " + server.getHandlerLargestPoolSize());
        assertEquals(200, send(req().POST(HttpRequest.BodyPublishers.ofString(PING)).build()).statusCode(),
            "server still serves after the flood");
    }

    @Test
    void handlerPool_unlimitedPendingStillBounded() throws Exception {
        cli.getConfig().mcp_http_max_pending_requests = "0";
        start();
        assertEquals(68, server.getHandlerMaxThreads());
        assertEquals(64, server.getHandlerQueueCapacity());
    }
}
