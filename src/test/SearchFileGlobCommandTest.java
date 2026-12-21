// @file_purpose Command-level tests of search --include_files/--exclude_files/--case_sensitive_files against a fake Meilisearch HTTP server: results, pushed filter, paging, cap footer, unchanged output without globs
// @keywords search include_files exclude_files case_sensitive_files fake Meilisearch HttpServer offset paging File filter footer byte-identical count rejection runSearchFiltered
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import lynxindex.*;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

public class SearchFileGlobCommandTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir Path tempDir;
    private HttpServer server;
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    /** Ranked chunk paths served by the fake index (offset/limit honoured, filter ignored). */
    private volatile List<String> corpus = List.of();
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", ex -> reply(ex, "{\"status\":\"available\"}"));
        server.createContext("/indexes", ex -> {
            JsonNode body = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            requests.add(body);
            int off = body.path("offset").asInt(0);
            int lim = body.path("limit").asInt(20);
            StringBuilder hits = new StringBuilder();
            List<String> c = corpus;
            for (int i = off; i < Math.min(c.size(), off + lim); i++) {
                if (hits.length() > 0) hits.append(',');
                hits.append("{\"id\":").append(i).append(",\"source\":\"linux\",\"path\":\"").append(c.get(i))
                    .append("\",\"start_line\":1,\"end_line\":9,\"type\":\"code\",\"content\":\"line ").append(i).append("\"}");
            }
            reply(ex, "{\"hits\":[" + hits + "]}");
        });
        server.start();
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        cli.getConfig().meili_host = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        if (Database.isInitialized()) Database.close();
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, String json) throws java.io.IOException {
        byte[] out = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static List<String> paths(int n, java.util.function.IntFunction<String> f) {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(f.apply(i));
        return l;
    }

    private String lastFilter() { return requests.get(requests.size() - 1).path("filter").asText(""); }

    // ---- without globs: unchanged ------------------------------------------

    @Test
    void noGlobs_singleRequestWithoutOffset_andOutputIdenticalToPrintResults() throws Exception {
        corpus = List.of("linux/a.c", "linux/b.h", "linux/a.c", "linux/c.md");
        String out = run("search", "kmalloc", "--type", "code");
        assertEquals(1, requests.size());
        assertFalse(requests.get(0).has("offset"), "request body must not change without globs");
        assertEquals(100, requests.get(0).path("limit").asInt());
        assertEquals("type = \"code\"", lastFilter());

        List<MeiliClient.SearchHit> expected = SearchCommand.collapseByPath(List.of(
            new MeiliClient.SearchHit(0, "linux", "linux/a.c", 1, 9, "code", "line 0", "line 0"),
            new MeiliClient.SearchHit(1, "linux", "linux/b.h", 1, 9, "code", "line 1", "line 1"),
            new MeiliClient.SearchHit(2, "linux", "linux/a.c", 1, 9, "code", "line 2", "line 2"),
            new MeiliClient.SearchHit(3, "linux", "linux/c.md", 1, 9, "code", "line 3", "line 3")), 20);
        ByteArrayOutputStream ref = new ByteArrayOutputStream();
        SearchCommand.printResults(new ConsoleOutput(new PrintStream(ref), false), expected, true);
        assertEquals(ref.toString(), out);
        assertFalse(out.contains("File filter"));
        assertTrue(out.contains("3 result(s) (MATCHES = matched chunks in fetched window)\nNext: read_file_lines"), out);
    }

    @Test
    void caseSensitiveFilesAlone_changesNothing() {
        corpus = List.of("linux/a.c", "linux/b.h");
        String out = run("search", "x", "--case_sensitive_files", "true");
        assertFalse(requests.get(0).has("offset"));
        assertTrue(out.contains("linux/a.c") && out.contains("linux/b.h"), out);
    }

    // ---- results ------------------------------------------------------------

    @Test
    void includeOnly_keepsOnlyMatchingPaths() {
        corpus = List.of("linux/mm/slab.c", "linux/fs/ext4/a.c", "linux/mm/slab.h", "linux/mm/page.c");
        String out = run("search", "kmalloc", "--include_files", "mm/*.c");
        assertTrue(out.contains("linux/mm/slab.c") && out.contains("linux/mm/page.c"), out);
        assertFalse(out.contains("ext4") || out.contains("slab.h"), out);
        assertTrue(out.contains("File filter: 2 of 4 scanned chunks matched (include mm/*.c)"), out);
        assertTrue(out.contains("2 result(s)"), out);
    }

    @Test
    void excludeOnly_dropsMatchingPaths() {
        corpus = List.of("linux/a.c", "linux/README.md", "linux/Documentation/x.txt", "linux/b.c");
        String out = run("search", "x", "--exclude_files", "*.md,Documentation/*");
        assertTrue(out.contains("linux/a.c") && out.contains("linux/b.c"), out);
        assertFalse(out.contains("README.md") || out.contains("linux/Documentation"), out);
    }

    @Test
    void both_excludeWins() {
        corpus = List.of("linux/a.c", "linux/a_test.c", "linux/b.h");
        String out = run("search", "x", "--include_files", "[\"*.c\",\"*.h\"]", "--exclude_files", "*test*");
        assertTrue(out.contains("linux/a.c") && out.contains("linux/b.h"), out);
        assertFalse(out.contains("a_test.c"), out);
    }

    @Test
    void caseInsensitiveByDefault_caseSensitiveOnRequest() {
        corpus = List.of("linux/README.md", "linux/readme.txt");
        String ci = run("search", "x", "--include_files", "README*");
        assertTrue(ci.contains("README.md") && ci.contains("readme.txt"), ci);
        String cs = run("search", "x", "--include_files", "README*", "--case_sensitive_files", "true");
        assertTrue(cs.contains("README.md"), cs);
        assertFalse(cs.contains("readme.txt"), cs);
        assertTrue(cs.contains("case-sensitive"), cs);
    }

    // ---- pushed filter ------------------------------------------------------

    @Test
    void pushedFilter_isAndedToSourceTypeExt() {
        corpus = List.of("linux/a.c");
        run("search", "x", "--type", "code", "--ext", ".c", "--include_files", "*.c", "--exclude_files", "*.md", "--facets", "false");
        assertEquals("type = \"code\" AND ext = \".c\" AND ext = \".c\" AND ext != \".md\"", lastFilter());
    }

    @Test
    void pushedFilter_startsWithButNoPathPrefixPushdown() {
        corpus = List.of("linux/fs/ext4/a.c");
        run("search", "x", "--include_files", "fs/ext4/*.c,Kconfig*", "--exclude_files", "Documentation/*", "--facets", "false");
        assertEquals("(ext = \".c\" OR filename STARTS WITH \"Kconfig\")", lastFilter(),
                "filename prefix is pushed (verified on Meilisearch 1.46); no path STARTS WITH, exclude not pushed");
    }

    // ---- paging and cap -----------------------------------------------------

    @Test
    void narrowInclude_needsMoreThanOnePage() {
        corpus = paths(300, i -> i == 230 ? "linux/mm/slab.c" : "linux/fs/x" + i + ".h");
        String out = run("search", "kmalloc", "--include_files", "mm/*.c", "--max_chunks", "300", "--facets", "false");
        assertTrue(out.contains("linux/mm/slab.c"), out);
        assertEquals(List.of(0, 100, 200), requests.stream().map(r -> r.path("offset").asInt(0)).toList());
        assertTrue(out.contains("File filter: 1 of 300 scanned chunks matched (include mm/*.c)"), out);
        assertTrue(out.contains("Raise --max_chunks"), "1 < limit 20 and the scan stopped at the cap: " + out);
    }

    @Test
    void capReached_noResult_showsFooterAndHint() {
        corpus = paths(300, i -> i == 230 ? "linux/mm/slab.c" : "linux/fs/x" + i + ".h");
        String out = run("search", "kmalloc", "--include_files", "mm/*.c", "--facets", "false");
        assertTrue(out.startsWith("No results for: kmalloc") || out.contains("No results for: kmalloc"), out);
        assertTrue(out.contains("File filter: 0 of 100 scanned chunks matched (include mm/*.c)"), out);
        assertTrue(out.contains("Raise --max_chunks"), out);
        assertEquals(1, requests.size());
    }

    @Test
    void capReached_fewResults_showsHint() {
        corpus = paths(300, i -> i % 50 == 0 ? "linux/mm/f" + i + ".c" : "linux/fs/x" + i + ".h");
        String out = run("search", "kmalloc", "--include_files", "mm/*.c", "--max_chunks", "200");
        assertTrue(out.contains("4 result(s)"), out);
        assertTrue(out.contains("File filter: 4 of 200 scanned chunks matched"), out);
        assertTrue(out.contains("Raise --max_chunks"), out);
        assertTrue(out.indexOf("File filter") < out.indexOf("Next: read_file_lines"), "footer sits before the Next line");
    }

    @Test
    void stopsEarlyOnceLimitFilesFound() {
        corpus = paths(1000, i -> "linux/mm/f" + i + ".c");
        String out = run("search", "x", "--include_files", "*.c", "--limit", "5", "--max_chunks", "1000");
        assertTrue(out.contains("5 of >=100 files (MATCHES"), out); // ticket 3510: stopped early, lower bound
        assertEquals(1, requests.size());
        assertFalse(out.contains("File filter"), "nothing dropped, no footer: " + out);
    }

    @Test
    void collapseFalse_limitCountsChunks() {
        corpus = paths(50, i -> i % 2 == 0 ? "linux/a.c" : "linux/b.h");
        String out = run("search", "x", "--include_files", "*.c", "--collapse", "false", "--limit", "10");
        assertTrue(out.contains("10 result(s)"), out);
        assertFalse(out.contains("b.h"), out);
    }

    // ---- shared plumbing ----------------------------------------------------

    @Test
    void runSearchFiltered_collapseFalse_truncatesToLimit() throws Exception {
        corpus = paths(300, i -> "linux/a.c");
        SearchCommand.Filtered r = SearchCommand.runSearchFiltered(cli.getConfig(), "x", "", List.of(), 30, 1000,
            false, SearchFileFilter.parse("*.c", null, false));
        assertEquals(30, r.hits().size());
        assertNull(r.footer());
    }
}
