// @file_purpose Programmatic agent-loop simulation: MCP tool sequence (search → read_file_lines → list_folder) on this project's own Java sources — gated on localhost:7700
// @keywords agent loop MCP tools search read_file_lines list_folder find_files list_sources project sources Chunker TsParser McpProtocolHandler
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Simulates an agent tool loop against small per-test fixture corpora made from this project's own sources.
 *
 * <p>Each test copies one real project file (src/lynxindex/*.java) into a fresh temp dir, indexes it,
 * and drives the MCP protocol handler through a realistic sequence:
 *   search → read_file_lines → list_folder
 *
 * <p>Each test uses its own unique source name so test runs are fully isolated.
 *
 * <p>Gated on Meilisearch at localhost:7700 and on the chosen source file existing
 * (resolved relative to the working directory, i.e. the project root); skips cleanly otherwise.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class AgentLoopSimulationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Project root; run.sh starts the test JVM from the project root, so the working directory is used. */
    private static final Path PROJECT_ROOT = Path.of("").toAbsolutePath();

    /** Per-instance source name — unique per test JVM run + test method. */
    private String source;

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private McpProtocolHandler server;
    private MeiliClient meili;
    private String indexName;

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(Files.isDirectory(PROJECT_ROOT.resolve("src/lynxindex")),
            "Project sources not found under " + PROJECT_ROOT + " - skipping AgentLoopSimulationTest");

        // Unique source per test instance
        source = "agent_sim_" + System.currentTimeMillis() + "_" + Thread.currentThread().getId();

        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("sim.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
        cli.setStrictNonInteractive(true);
        cli.getConsole().setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        cli.getConsole().setColorsEnabled(false);

        LynxIndexConfiguration cfg = cli.getConfig();
        indexName = cfg.meili_index_name;

        String key = resolveTestKey(cfg);
        meili = new MeiliClient(cfg.meili_host, key);

        TestMeili.assumeAvailable(meili.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping AgentLoopSimulationTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping AgentLoopSimulationTest");

        server = new McpProtocolHandler(cli);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long t = meili.deleteDocumentsByFilter(indexName, "source = \"" + source + "\"");
                meili.waitForTask(t, 15_000);
            } catch (Exception ignored) {}
        }
    }

    // =========================================================================
    // Agent loop tests - one project source file per test for full isolation
    // =========================================================================

    /**
     * Indexes the byte-based Chunker and confirms search finds it.
     * Query uses distinctive identifiers from the file.
     */
    @Test
    void agentLoop_chunker_findsExpectedFile() throws Exception {
        String relPath = "src/lynxindex/Chunker.java";
        String query = "Chunker overlapping UTF-8 chunks overlapMinLines targetBytes";
        indexProjectFile(relPath, query);
        runAgentLoop(query, Path.of(relPath).getFileName().toString(), "Chunker");
    }

    /**
     * Indexes the Tree-sitter parser wrapper and confirms search finds it.
     */
    @Test
    void agentLoop_tsParser_findsExpectedFile() throws Exception {
        String relPath = "src/lynxindex/parsing/TsParser.java";
        String query = "TsParser Tree-sitter parser ts_parser_set_language AutoCloseable";
        indexProjectFile(relPath, query);
        runAgentLoop(query, Path.of(relPath).getFileName().toString(), "TsParser");
    }

    /**
     * Indexes the MCP JSON-RPC protocol handler and confirms search finds it.
     */
    @Test
    void agentLoop_mcpProtocolHandler_findsExpectedFile() throws Exception {
        String relPath = "src/lynxindex/McpProtocolHandler.java";
        String query = "McpProtocolHandler JSON-RPC processMessage tools/call read_file_lines";
        indexProjectFile(relPath, query);
        runAgentLoop(query, Path.of(relPath).getFileName().toString(), "McpProtocolHandler");
    }

    // =========================================================================
    // tools/list — core tools registered (offline, no Meili needed)
    // =========================================================================

    @Test
    void toolsList_hasCoreTools() throws Exception {
        String req = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
        JsonNode resp = MAPPER.readTree(server.processMessage(req));
        JsonNode tools = resp.path("result").path("tools");
        List<String> names = new ArrayList<>();
        tools.forEach(t -> names.add(t.path("name").asText()));
        for (String expected : new String[]{
                "version", "help", "search", "search_by_filename", "read_file_lines",
                "list_folder", "source_list"}) {
            assertTrue(names.contains(expected), expected + " must be registered; got: " + names);
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    /**
     * Copies one project source file into a temp fixture dir and indexes it.
     * First asserts that every query term really occurs in the file (case-insensitive),
     * so the test fails clearly if the file changes and the query drifts.
     */
    private void indexProjectFile(String relPath, String query) throws Exception {
        Path src = PROJECT_ROOT.resolve(relPath);
        assumeTrue(Files.isRegularFile(src),
            "Project file not found: " + src + " - skipping this test");

        String content = Files.readString(src).toLowerCase();
        for (String term : query.split("\\s+")) {
            assertTrue(content.contains(term.toLowerCase()),
                "Query term '" + term + "' no longer occurs in " + relPath + " - update the test query");
        }

        Path fixtureDir = tempDir.resolve("fixture");
        Files.createDirectories(fixtureDir);
        Path dest = fixtureDir.resolve(Path.of(relPath).getFileName());
        Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);

        run("index_file", dest.toString(), "--source", source);
        run("reindex", "--source", source);
        TestWait.waitUntil("Meilisearch lists the indexed chunks of " + source, () -> {
            try { return meili.countDocumentsForSource(indexName, source) > 0; }
            catch (Exception e) { return false; }
        });
    }

    private void runAgentLoop(String query, String expectedFilename, String label) throws Exception {
        // --- Step 1: search ---
        ObjectNode searchArgs = MAPPER.createObjectNode()
            .put("query", query)
            .put("source", source)
            .put("limit", 5);
        String searchResp = callTool("search", searchArgs, 1);

        assertFalse(searchResp.isBlank(),
            "[" + label + "] search returned empty text for query: " + query);
        assertTrue(searchResp.contains(expectedFilename),
            "[" + label + "] Expected '" + expectedFilename + "' in search results.\n" +
            "Query: " + query + "\nGot:\n" + searchResp);

        // --- Step 2: read_file_lines on first chunk ---
        String chunkUid = extractFirstChunkUid(searchResp);
        if (chunkUid != null) {
            ObjectNode expandArgs = MAPPER.createObjectNode()
                .put("uid", chunkUid)
                .put("context_lines", 5);
            String expandResp = callTool("read_file_lines", expandArgs, 2);
            assertFalse(expandResp.isBlank(),
                "[" + label + "] read_file_lines returned empty text for chunk " + chunkUid);
        }

        // --- Step 3: list_folder ---
        ObjectNode exploreArgs = MAPPER.createObjectNode().put("source", source);
        String exploreResp = callTool("list_folder", exploreArgs, 3);
        assertFalse(exploreResp.isBlank(),
            "[" + label + "] list_folder returned empty text");
    }

    private String callTool(String toolName, ObjectNode arguments, int id) throws Exception {
        ObjectNode req = MAPPER.createObjectNode()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", "tools/call");
        ObjectNode params = MAPPER.createObjectNode().put("name", toolName);
        params.set("arguments", arguments);
        req.set("params", params);

        JsonNode resp = MAPPER.readTree(server.processMessage(MAPPER.writeValueAsString(req)));
        assertFalse(resp.has("error"),
            "MCP error calling " + toolName + ": " + resp.path("error"));
        return resp.path("result").path("content").get(0).path("text").asText();
    }

    /**
     * Extracts the first chunk id from search output.
     * Output format: "ID|PATH|LINES" with lines like "12345|source/file.c|1-50|...".
     */
    /** The first chunk UID (C-...) of a search table, or null. */
    private static String extractFirstChunkUid(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\bC-[0-9A-Z]+").matcher(text);
        return m.find() ? m.group() : null;
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static String resolveTestKey(LynxIndexConfiguration cfg) {
        String envName = cfg.meili_master_key_env_name;
        if (envName != null && !envName.isBlank() && !"None".equalsIgnoreCase(envName)) {
            String k = System.getenv(envName);
            if (k != null && !k.isBlank()) return k;
        }
        String fallback = System.getenv("MEILI_MASTER_KEY");
        return (fallback != null && !fallback.isBlank()) ? fallback : "aSampleMasterKey123456";
    }
}
