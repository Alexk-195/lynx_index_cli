// @file_purpose Tests for LynxIndexHttpMcpServer: transport-level HTTP request/response shaping
// @keywords HTTP jsonrpc-2.0 initialize tools/list tools/call Authorization Bearer 404 405 415 mcp_http_auth_token MCP-Protocol-Version Mcp-Method Mcp-Name HeaderMismatch -32020 -32022 server/discover skills/list end-to-end host
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class LynxIndexHttpMcpServerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;
    private LynxIndexHttpMcpServer server;
    private HttpClient httpClient;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.getConsole().setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        cli.getConsole().setColorsEnabled(false);
        cli.setStrictNonInteractive(true);

        // Enable HTTP transport in the config the CLI already holds
        cli.getConfig().mcp_http_enabled = "True";
        cli.getConfig().mcp_http_bind_address = "127.0.0.1";
        cli.getConfig().mcp_http_auth_token = "None";
        cli.getConfig().mcp_http_max_pending_requests = "16";

        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0); // ephemeral port
        httpClient = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private URI mcpUri() {
        return URI.create("http://127.0.0.1:" + port + "/mcp");
    }

    private HttpResponse<String> postJson(String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(mcpUri())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJsonWithAuth(String body, String token) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(mcpUri())
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + token)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode parse(String json) throws Exception {
        return MAPPER.readTree(json);
    }

    private String jsonRpc(int id, String method, String params) {
        String p = (params == null || params.isBlank()) ? "{}" : params;
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + p + "}";
    }

    private String notification(String method) {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"" + method + "\"}";
    }

    private void indexFile(String filename, String source) throws Exception {
        Path f = tempDir.resolve(filename);
        Files.writeString(f, "line1\nline2\nline3\n");
        cli.initializeArgs(new String[]{"index_file", f.toString(), "--source", source});
        cli.runNonInteractive();
    }

    // =========================================================================
    // Transport routing
    // =========================================================================

    @Test
    void wrongPath_returns404() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/other"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(404, resp.statusCode());
    }

    @Test
    void getMethod_returns405() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(mcpUri())
            .GET()
            .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(405, resp.statusCode());
    }

    @Test
    void missingContentType_returns415() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(mcpUri())
            .POST(HttpRequest.BodyPublishers.ofString("{}"))
            .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(415, resp.statusCode());
    }

    @Test
    void notification_returns202() throws Exception {
        HttpResponse<String> resp = postJson(notification("notifications/initialized"));
        assertEquals(202, resp.statusCode());
        assertTrue(resp.body() == null || resp.body().isBlank());
    }

    // =========================================================================
    // MCP protocol — initialize
    // =========================================================================

    @Test
    void initialize_returnsProtocolVersion() throws Exception {
        String body = jsonRpc(1, "initialize",
            "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());
        assertEquals("application/json", resp.headers().firstValue("Content-Type").orElse(""));

        JsonNode r = parse(resp.body());
        assertEquals("2.0", r.path("jsonrpc").asText());
        assertEquals(1, r.path("id").asInt());
        assertEquals("2024-11-05", r.path("result").path("protocolVersion").asText());
        assertEquals("lynx_index", r.path("result").path("serverInfo").path("name").asText());
        assertFalse(r.has("error"), "Unexpected error: " + r.path("error"));
    }

    // =========================================================================
    // MCP protocol — tools/list
    // =========================================================================

    @Test
    void toolsList_returnsAllTools() throws Exception {
        String body = jsonRpc(2, "tools/list", null);
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        JsonNode tools = r.path("result").path("tools");
        assertTrue(tools.isArray(), "Expected array of tools");
        assertEquals(18, tools.size(), "Expected exactly 18 tools");
    }

    @Test
    void toolsList_toolNamesAreCorrect() throws Exception {
        String body = jsonRpc(3, "tools/list", null);
        HttpResponse<String> resp = postJson(body);

        JsonNode r = parse(resp.body());
        JsonNode tools = r.path("result").path("tools");
        Set<String> names = new HashSet<>();
        for (JsonNode t : tools) names.add(t.path("name").asText());
        assertTrue(names.contains("version"));
        assertTrue(names.contains("help"));
        assertTrue(names.contains("search"));
        assertTrue(names.contains("search_by_filename"));
        assertTrue(names.contains("read_file_lines"));
        assertFalse(names.contains("read_lines"));
        assertFalse(names.contains("read_chunk"));
        assertFalse(names.contains("read_file"));
        assertTrue(names.contains("list_folder"));
        assertTrue(names.contains("source_list"));
        for (String reportTool : new String[]{"report_add", "report_list", "report_run", "report_remove"}) {
            assertTrue(names.contains(reportTool), reportTool);
        }
        assertTrue(names.contains("search_regex"),    "search_regex is exposed (ticket 2300)");
        assertTrue(names.contains("search_count"),    "search_count is exposed (ticket 2300)");
        assertTrue(names.contains("search_by_element"), "search_by_element is exposed (ticket 2441)");
        assertTrue(names.contains("read_outline"),    "read_outline is exposed (ticket 2442)");
        assertTrue(names.contains("read_element"),    "read_element is exposed (ticket 2443)");
        assertFalse(names.contains("index_file"),     "index_file is CLI/prompt only: MCP is read-only");
        assertFalse(names.contains("search_code"),     "search_code must be gone");
        assertFalse(names.contains("search_docs"),     "search_docs must be gone");
        assertFalse(names.contains("search_examples"), "search_examples must be gone");
    }

    // =========================================================================
    // MCP protocol — tools/call (offline, DB-only)
    // =========================================================================

    @Test
    void toolsCall_findFile_emptyDB_returnsCleanResult() throws Exception {
        String body = jsonRpc(4, "tools/call",
            "{\"name\":\"find_files\",\"arguments\":{\"name\":\"socket.c\"}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        assertFalse(r.has("error"), "Unexpected JSON-RPC error: " + r.path("error"));
        JsonNode result = r.path("result");
        assertFalse(result.path("isError").asBoolean(),
            "Empty find_files should not be isError=true");
    }

    @Test
    void toolsCall_findFile_withIndexedFile_returnsHit() throws Exception {
        indexFile("mysocket.c", "testproject");
        String body = jsonRpc(5, "tools/call",
            "{\"name\":\"find_files\",\"arguments\":{\"name\":\"socket\"}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        String text = r.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.contains("mysocket.c"), "Expected filename in result, got: " + text);
    }

    @Test
    void toolsCall_unknownTool_isError() throws Exception {
        String body = jsonRpc(6, "tools/call",
            "{\"name\":\"no_such_tool\",\"arguments\":{}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        assertFalse(r.has("error"), "Error should be in result.isError, not JSON-RPC error");
        assertTrue(r.path("result").path("isError").asBoolean());
    }

    @Test
    void toolsCall_indexFile_isUnknownTool() throws Exception {
        // MCP is read-only (ticket 1984): index_file answers exactly like any unknown tool.
        String body = jsonRpc(6, "tools/call",
            "{\"name\":\"index_file\",\"arguments\":{\"path\":\"/tmp/x.c\",\"source\":\"s\"}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        assertFalse(r.has("error"), "Error should be in result.isError, not JSON-RPC error");
        assertTrue(r.path("result").path("isError").asBoolean());
        String text = r.path("result").path("content").get(0).path("text").asText();
        assertEquals("Error: Unknown tool: index_file", text);
    }

    @Test
    void toolsCall_missingRequiredParam_isError() throws Exception {
        // search without 'query'
        String body = jsonRpc(7, "tools/call",
            "{\"name\":\"search\",\"arguments\":{\"source\":\"linux\"}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        assertTrue(r.path("result").path("isError").asBoolean());
        String text = r.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Error:"), "Expected 'Error:' prefix, got: " + text);
    }

    @Test
    void toolsCall_search_meiliUnreachable_isError() throws Exception {
        cli.getConfig().meili_host = "http://localhost:19999";
        String body = jsonRpc(8, "tools/call",
            "{\"name\":\"search\",\"arguments\":{\"query\":\"tcp\"}}");
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        assertTrue(r.path("result").path("isError").asBoolean(),
            "Unreachable Meili should produce isError=true");
        String text = r.path("result").path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Error:"), "Expected 'Error:' prefix, got: " + text);
        assertFalse(text.contains("at lynxindex"), "Should not contain stack trace, got: " + text);
    }

    // =========================================================================
    // Auth
    // =========================================================================

    @Test
    void auth_missingToken_returns401() throws Exception {
        cli.getConfig().mcp_http_auth_token = "secret123";
        // Re-create server with auth enabled
        server.close();
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);

        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonRpc(1, "initialize", "{}")))
            .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, resp.statusCode());
    }

    @Test
    void auth_correctToken_returns200() throws Exception {
        cli.getConfig().mcp_http_auth_token = "secret123";
        server.close();
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);

        HttpResponse<String> resp = postJsonWithAuth(
            jsonRpc(1, "initialize", "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{}}"),
            "secret123");
        assertEquals(200, resp.statusCode());
        JsonNode r = parse(resp.body());
        assertFalse(r.has("error"));
        assertEquals("2024-11-05", r.path("result").path("protocolVersion").asText());
    }

    @Test
    void auth_wrongToken_returns401() throws Exception {
        cli.getConfig().mcp_http_auth_token = "secret123";
        server.close();
        server = new LynxIndexHttpMcpServer(cli);
        port = server.start(0);

        HttpResponse<String> resp = postJsonWithAuth(
            jsonRpc(1, "initialize", "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{}}"),
            "wrong");
        assertEquals(401, resp.statusCode());
    }

    // =========================================================================
    // Unknown method
    // =========================================================================

    @Test
    void unknownMethod_returnsJsonRpcError() throws Exception {
        String body = jsonRpc(9, "no/such/method", null);
        HttpResponse<String> resp = postJson(body);
        assertEquals(200, resp.statusCode());

        JsonNode r = parse(resp.body());
        assertEquals(-32601, r.path("error").path("code").asInt());
    }

    // =========================================================================
    // Modern (2026-07-28) requests and the Skills extension (ticket 2870)
    // =========================================================================

    private static final String MODERN_META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\","
        + "\"io.modelcontextprotocol/clientInfo\":{\"name\":\"ExampleClient\",\"version\":\"1.0.0\"},"
        + "\"io.modelcontextprotocol/clientCapabilities\":{}}";

    private static String modernBody(int id, String method, String extra) {
        String p = extra == null ? "{" + MODERN_META + "}" : "{" + MODERN_META + "," + extra + "}";
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + p + "}";
    }

    /** POST with the given extra headers (name, value, name, value, ...). */
    private HttpResponse<String> postWithHeaders(String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(mcpUri())
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream");
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return httpClient.send(b.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A spec-conforming modern request: body _meta plus the mirrored headers. */
    private JsonNode modernCall(int id, String method, String extra, String mcpName) throws Exception {
        List<String> h = new java.util.ArrayList<>(List.of("MCP-Protocol-Version", "2026-07-28", "Mcp-Method", method));
        if (mcpName != null) { h.add("Mcp-Name"); h.add(mcpName); }
        HttpResponse<String> resp = postWithHeaders(modernBody(id, method, extra), h.toArray(new String[0]));
        assertEquals(200, resp.statusCode(), resp.body());
        JsonNode r = parse(resp.body());
        assertFalse(r.has("error"), "Unexpected error: " + r.path("error"));
        return r.path("result");
    }

    @Test
    void modern_missingHeaders_is400HeaderMismatch() throws Exception {
        HttpResponse<String> resp = postJson(modernBody(1, "server/discover", null));
        assertEquals(400, resp.statusCode());
        assertEquals(-32020, parse(resp.body()).path("error").path("code").asInt());
    }

    @Test
    void modern_mismatchingHeaders_are400() throws Exception {
        HttpResponse<String> wrongMethod = postWithHeaders(modernBody(1, "server/discover", null),
            "MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "tools/list");
        assertEquals(400, wrongMethod.statusCode());
        assertEquals(-32020, parse(wrongMethod.body()).path("error").path("code").asInt());

        HttpResponse<String> wrongVersion = postWithHeaders(modernBody(1, "server/discover", null),
            "MCP-Protocol-Version", "2025-11-25", "Mcp-Method", "server/discover");
        assertEquals(400, wrongVersion.statusCode());
        assertEquals(-32020, parse(wrongVersion.body()).path("error").path("code").asInt());

        String read = modernBody(1, "resources/read", "\"uri\":\"skill://lynx-search/SKILL.md\"");
        HttpResponse<String> noName = postWithHeaders(read,
            "MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "resources/read");
        assertEquals(400, noName.statusCode());
        HttpResponse<String> wrongName = postWithHeaders(read,
            "MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "resources/read", "Mcp-Name", "skill://other/SKILL.md");
        assertEquals(400, wrongName.statusCode());
        assertEquals(-32020, parse(wrongName.body()).path("error").path("code").asInt());
    }

    @Test
    void modern_base64McpName_isDecoded() throws Exception {
        String uri = "skill://lynx-search/SKILL.md";
        String encoded = "=?base64?" + java.util.Base64.getEncoder().encodeToString(uri.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "?=";
        JsonNode r = modernCall(1, "resources/read", "\"uri\":\"" + uri + "\"", encoded);
        assertEquals(uri, r.path("contents").get(0).path("uri").asText());
    }

    @Test
    void modern_unsupportedVersion_is400_unknownMethod_is404() throws Exception {
        String old = modernBody(1, "server/discover", null).replace("2026-07-28", "1900-01-01");
        HttpResponse<String> v = postWithHeaders(old, "MCP-Protocol-Version", "1900-01-01", "Mcp-Method", "server/discover");
        assertEquals(400, v.statusCode());
        assertEquals(-32022, parse(v.body()).path("error").path("code").asInt());

        HttpResponse<String> m = postWithHeaders(modernBody(2, "no/such/method", null),
            "MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "no/such/method");
        assertEquals(404, m.statusCode());
        assertEquals(-32601, parse(m.body()).path("error").path("code").asInt());
    }

    @Test
    void modern_unknownSkillFile_isInvalidParamsWith200() throws Exception {
        String uri = "skill://lynx-search/../SKILL.md";
        HttpResponse<String> resp = postWithHeaders(modernBody(1, "resources/read", "\"uri\":\"" + uri + "\""),
            "MCP-Protocol-Version", "2026-07-28", "Mcp-Method", "resources/read", "Mcp-Name", uri);
        assertEquals(200, resp.statusCode());
        assertEquals(-32602, parse(resp.body()).path("error").path("code").asInt());
    }

    @Test
    void legacy_headersAreIgnored_andInitializeUnchanged() throws Exception {
        HttpResponse<String> resp = postWithHeaders(jsonRpc(1, "initialize",
                "{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{}}"),
            "MCP-Protocol-Version", "2025-06-18");
        assertEquals(200, resp.statusCode());
        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2024-11-05\","
            + "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"lynx_index\",\"version\":\""
            + LynxIndexCLI.VERSION + "\"}}}", resp.body());
    }

    /**
     * A host speaking the Skills extension end to end over HTTP: discover, list, load SKILL.md with digest, size and
     * front-matter verification, resolve the relative reference to the supporting file and verify that too.
     */
    @Test
    void modernHost_loadsSkillEndToEnd() throws Exception {
        JsonNode discover = modernCall(1, "server/discover", null, null);
        assertTrue(discover.path("capabilities").path("extensions").has("io.modelcontextprotocol/skills"));
        assertTrue(discover.path("capabilities").has("resources"));

        JsonNode entry = modernCall(2, "skills/list", null, null).path("skills").get(0);
        String skillUri = entry.path("uri").asText();
        Map<String, JsonNode> manifest = new LinkedHashMap<>();
        for (JsonNode r : entry.path("resources")) manifest.put(r.path("uri").asText(), r);
        assertTrue(manifest.containsKey(skillUri));

        String skillText = verifiedRead(3, skillUri, manifest);
        assertEquals(MAPPER.valueToTree(McpSkills.parseFrontmatter(skillText)), entry.path("frontmatter"));

        // Relative reference in SKILL.md, resolved against the skill root.
        assertTrue(skillText.contains("`references/reports.md`"));
        String root = skillUri.substring(0, skillUri.length() - "SKILL.md".length());
        String reportsUri = root + "references/reports.md";
        assertTrue(manifest.containsKey(reportsUri), "the reference must be in the manifest");
        String reports = verifiedRead(4, reportsUri, manifest);
        assertTrue(reports.startsWith("# Writing reports"));

        assertEquals(entry, modernCall(5, "skills/get", "\"uri\":\"" + skillUri + "\"", null).path("skill"));
    }

    private String verifiedRead(int id, String uri, Map<String, JsonNode> manifest) throws Exception {
        JsonNode c = modernCall(id, "resources/read", "\"uri\":\"" + uri + "\"", uri).path("contents").get(0);
        byte[] bytes = c.path("text").asText().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(manifest.get(uri).path("size").asInt(), bytes.length, "size of " + uri);
        assertEquals(manifest.get(uri).path("digest").asText(), McpSkills.digest(bytes), "digest of " + uri);
        return c.path("text").asText();
    }

    // =========================================================================
    // Meili-dependent tests (gated on reachability)
    // =========================================================================

    private static final String TEST_INDEX = "lynx_http_mcp_test_" + System.currentTimeMillis();
    private MeiliClient meili;

    private MeiliClient buildMeili() {
        String key = System.getenv("MEILI_MASTER_KEY");
        if (key == null || key.isBlank()) key = "aSampleMasterKey123456";
        return new MeiliClient(TestMeili.url(), key);
    }

    private boolean cliCanAuthenticate() {
        String keyEnvName = cli.getConfig().meili_master_key_env_name;
        String key = null;
        if (keyEnvName != null && !keyEnvName.isBlank() && !"None".equalsIgnoreCase(keyEnvName)) {
            key = System.getenv(keyEnvName);
        }
        MeiliClient cliMeili = new MeiliClient(cli.getConfig().meili_host, key);
        return cliMeili.canAuthenticate();
    }

    @Test
    void toolsCall_searchCode_hit_overHttp() throws Exception {
        meili = buildMeili();
        TestMeili.assumeAvailable(meili.isReachable(), "Meilisearch not available — skipping");
        TestMeili.assumeAvailable(meili.canAuthenticate(), "Meilisearch auth failed — skipping");
        TestMeili.assumeAvailable(cliCanAuthenticate(), "CLI Meilisearch auth unavailable — skipping");

        String testIndex = TEST_INDEX + "_hit";
        try {
            meili.ensureIndexWithSettings(testIndex);
            long task = meili.addOrUpdateDocuments(testIndex, List.of(docMap(
                1L, "proj", "proj/net/socket.c", "code", ".c",
                "int tcp_connect(struct sock *sk) { return 0; }")));
            meili.waitForTask(task, 15_000);

            cli.getConfig().meili_index_name = testIndex;
            String body = jsonRpc(10, "tools/call",
                "{\"name\":\"search\",\"arguments\":{\"query\":\"tcp_connect\"}}");
            HttpResponse<String> resp = postJson(body);
            assertEquals(200, resp.statusCode());

            JsonNode r = parse(resp.body());
            assertFalse(r.path("result").path("isError").asBoolean(),
                "Expected success, got: " + r);
            String text = r.path("result").path("content").get(0).path("text").asText();
            assertTrue(text.contains("socket.c"), "Expected socket.c in result, got: " + text);
        } finally {
            try { meili.deleteIndex(testIndex); } catch (Exception ignored) {}
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static Map<String, Object> docMap(long id, String source, String path,
                                               String type, String ext, String content) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", id);
        d.put("type", type);
        d.put("source", source);
        d.put("path", path);
        d.put("filename", java.nio.file.Path.of(path).getFileName().toString());
        d.put("ext", ext);
        d.put("top_dir", source);
        d.put("path_depth", path.split("/").length);
        d.put("start_line", 1);
        d.put("end_line", 3);
        d.put("partial", false);
        d.put("start_byte", 0L);
        d.put("size_bytes", (long) content.length());
        d.put("content", content);
        d.put("mtime", null);
        d.put("line_count", null);
        d.put("version", null);
        return d;
    }
}
