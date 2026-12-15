// @file_purpose Tests of the weak-result line of search (ticket 2580): weak rule, formatter, and command output against a fake Meilisearch (scoped zero hits, unscoped weak, scoped enough hits, facets=false)
// @keywords SearchWeakResultTest weak result counts elsewhere isWeak weakLine scopeText facets source ext HttpServer
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import lynxindex.*;
import lynxindex.MeiliClient.SearchHit;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class SearchWeakResultTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static SearchHit hit(String path) {
        return new SearchHit(1, "src", path, 1, 5, "code", "t", "t");
    }

    private static Map<String, Long> values(Object... kv) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], ((Number) kv[i + 1]).longValue());
        return m;
    }

    // ---------------------------------------------------------------- rule and formatter

    @Test
    void weakMeansUnderThreeDistinctFiles() {
        assertTrue(SearchCommand.isWeak(List.of(), 20));
        assertTrue(SearchCommand.isWeak(List.of(hit("a"), hit("b")), 20));
        assertTrue(SearchCommand.isWeak(List.of(hit("a"), hit("a"), hit("a")), 20), "chunks of one file are one file");
        assertFalse(SearchCommand.isWeak(List.of(hit("a"), hit("b"), hit("c")), 20));
        assertEquals(3, SearchCommand.WEAK_FILES);
    }

    @Test
    void limitBelowTheConstantLowersTheBar() {
        assertFalse(SearchCommand.isWeak(List.of(hit("a")), 1));
        assertTrue(SearchCommand.isWeak(List.of(), 1));
    }

    @Test
    void scopeTextNamesTheFilters() {
        assertNull(SearchCommand.scopeText(null, null, null, null, null, false));
        assertEquals("linux", SearchCommand.scopeText("linux", null, null, null, null, false));
        assertEquals("linux, ext .c, path filter", SearchCommand.scopeText("linux", null, ".c", null, null, true));
        assertEquals("type docs, date filter", SearchCommand.scopeText(null, "docs", null, "2024-01-01", null, false));
    }

    @Test
    void lineForSourceFilter() {
        Map<String, Map<String, Long>> d = new LinkedHashMap<>();
        d.put("source", values("redis", 14, "doxygen", 3));
        d.put("ext", values(".c", 10, ".h", 7));
        assertEquals("0 in linux. Without the filter: redis 14, doxygen 3",
            SearchCommand.weakLine(0, "linux", d, "linux", null));
    }

    @Test
    void lineForSeveralFiltersLabelsDimensions() {
        Map<String, Map<String, Long>> d = new LinkedHashMap<>();
        d.put("source", values("redis", 14, "doxygen", 3));
        d.put("ext", values(".c", 10, ".h", 7));
        assertEquals("1 in linux, ext .py. Without the filters: by source: redis 14, doxygen 3 | by ext: .c 10, .h 7",
            SearchCommand.weakLine(1, "linux, ext .py", d, "linux", ".py"));
        assertEquals("0 in ext .py. Without the filter: .c 10, .h 7",
            SearchCommand.weakLine(0, "ext .py", d, null, ".py"));
    }

    @Test
    void pathOnlyFilterShowsBothDimensionsAndNamesThePath() {
        Map<String, Map<String, Long>> d = new LinkedHashMap<>();
        d.put("source", values("redis", 14));
        d.put("ext", values(".c", 14));
        assertEquals("0 in path filter. Without the filter: by source: redis 14 | by ext: .c 14",
            SearchCommand.weakLine(0, "path filter", d, null, null));
    }

    @Test
    void noMatchesWithoutFilter() {
        Map<String, Map<String, Long>> d = new LinkedHashMap<>();
        d.put("source", values());
        d.put("ext", values());
        assertEquals("0 in linux. Without the filter: no matches", SearchCommand.weakLine(0, "linux", d, "linux", null));
        assertNull(SearchCommand.weakLine(0, "linux", null, "linux", null));
    }

    // ---------------------------------------------------------------- command against a fake Meilisearch

    @Nested
    class Command {
        @TempDir Path tempDir;
        private HttpServer server;
        private volatile String scopedHits = "";
        private volatile String allFacets = "{\"source\":{\"redis\":14,\"doxygen\":3},\"ext\":{\".c\":10,\".h\":7}}";
        private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        private ByteArrayOutputStream baos;
        private LynxIndexCLI cli;

        @BeforeEach
        void setUp() throws Exception {
            Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/health", ex -> reply(ex, "{\"status\":\"available\"}"));
            server.createContext("/indexes", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(body);
                JsonNode n = MAPPER.readTree(body);
                boolean filtered = n.hasNonNull("filter") && !n.get("filter").asText().isBlank();
                boolean facets = n.has("facets");
                reply(ex, "{\"hits\":[" + (filtered ? scopedHits : "") + "]"
                    + (facets ? ",\"facetDistribution\":" + allFacets : "") + ",\"processingTimeMs\":1}");
            });
            server.start();
            baos = new ByteArrayOutputStream();
            cli = new LynxIndexCLI();
            cli.initialize();
            cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
            cli.getConfig().meili_host = "http://127.0.0.1:" + server.getAddress().getPort();
            new Projects(Database.getConnection()).ensureWithRootNode("src", "/x", new Nodes(Database.getConnection()));
        }

        @AfterEach
        void tearDown() {
            server.stop(0);
            if (Database.isInitialized()) Database.close();
        }

        private void reply(com.sun.net.httpserver.HttpExchange ex, String json) throws java.io.IOException {
            byte[] out = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        }

        private String hit(int id, String file) {
            return "{\"id\":" + id + ",\"source\":\"src\",\"path\":\"src/" + file + "\",\"start_line\":1,\"end_line\":5,"
                + "\"type\":\"code\",\"content\":\"text " + id + "\"}";
        }

        private String run(String... args) {
            baos.reset();
            bodies.clear();
            cli.initializeArgs(args);
            cli.runNonInteractive();
            return baos.toString();
        }

        @Test
        void scopedZeroHitsPrintCountsOfTheDroppedFacet() throws Exception {
            scopedHits = "";
            String out = run("search", "x", "--source", "src");
            assertTrue(out.contains("No results for: x"), out);
            assertTrue(out.contains("0 in src. Without the filter: redis 14, doxygen 3"), out);
            assertEquals(2, bodies.size(), "one extra request");
            JsonNode extra = MAPPER.readTree(bodies.get(1));
            assertFalse(extra.hasNonNull("filter"), "all filters dropped: " + bodies.get(1));
            assertEquals("[\"source\",\"ext\"]", extra.get("facets").toString());
            assertEquals("frequency", extra.path("matchingStrategy").asText());
        }

        @Test
        void scopedZeroHitsWithSourceAndExtShowBothDimensions() {
            scopedHits = "";
            String out = run("search", "x", "--source", "src", "--ext", ".py");
            assertTrue(out.contains("0 in src, ext .py. Without the filters: by source: redis 14, doxygen 3"
                + " | by ext: .c 10, .h 7"), out);
        }

        @Test
        void scopedFewFilesReplaceTheFacetLineBeforeNext() {
            scopedHits = hit(1, "a.c") + "," + hit(2, "b.c");
            String out = run("search", "x", "--source", "src");
            assertTrue(out.contains("2 in src. Without the filter: redis 14, doxygen 3\nNext:"), out);
            assertFalse(out.contains("Matches by"), out);
        }

        @Test
        void unscopedWeakResultPrintsNoExtraLineAndNoExtraRequest() {
            scopedHits = "";
            String out = run("search", "x");
            assertEquals(1, bodies.size());
            assertFalse(out.contains("Without the filter"), out);
        }

        @Test
        void scopedResultWithEnoughFilesPrintsNoWeakLine() {
            scopedHits = hit(1, "a.c") + "," + hit(2, "b.c") + "," + hit(3, "c.c");
            String out = run("search", "x", "--source", "src");
            assertEquals(1, bodies.size());
            assertFalse(out.contains("Without the filter"), out);
        }

        @Test
        void facetsFalseSwitchesTheLineOff() {
            scopedHits = "";
            String out = run("search", "x", "--source", "src", "--facets", "false");
            assertEquals(1, bodies.size());
            assertFalse(out.contains("Without the filter"), out);
            assertTrue(out.contains("No results for: x"), out);
        }

        @Test
        void globFilterIsNamedWithoutCounts() {
            scopedHits = "";
            String out = run("search", "x", "--include_files", "*.zz");
            assertTrue(out.contains("0 in path filter. Without the filter: by source: redis 14, doxygen 3"
                + " | by ext: .c 10, .h 7"), out);
        }
    }
}
