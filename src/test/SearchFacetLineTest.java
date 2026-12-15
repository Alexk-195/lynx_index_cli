// @file_purpose Tests of the search facet line (ticket 2590): request body, formatter rules, command output against a fake Meilisearch, count's matchingStrategy, and a Meili-gated check that the line equals count's numbers
// @keywords SearchFacetLineTest facets facetLine facetDistribution source ext matchingStrategy frequency count queryFacets searchPage HttpServer
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
public class SearchFacetLineTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Map<String, Map<String, Long>> dists(Map<String, Long> source, Map<String, Long> ext) {
        Map<String, Map<String, Long>> d = new LinkedHashMap<>();
        d.put("source", source);
        d.put("ext", ext);
        return d;
    }

    private static Map<String, Long> values(Object... kv) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], ((Number) kv[i + 1]).longValue());
        return m;
    }

    // ---------------------------------------------------------------- request body

    @Test
    void bodyHasFacetsOnlyWhenRequested() {
        ObjectNode plain = MeiliClient.buildSearchBody("q", "source = \"a\"", List.of(), 100, "frequency", null);
        ObjectNode none = MeiliClient.buildSearchBody("q", "source = \"a\"", List.of(), 100, "frequency", null, null);
        ObjectNode empty = MeiliClient.buildSearchBody("q", "source = \"a\"", List.of(), 100, "frequency", null,
            List.of());
        ObjectNode on = MeiliClient.buildSearchBody("q", "source = \"a\"", List.of(), 100, "frequency", null,
            SearchCommand.FACETS);
        assertFalse(plain.has("facets"));
        assertEquals(plain, none, "facets=null leaves the body unchanged");
        assertEquals(plain, empty);
        assertEquals("[\"source\",\"ext\"]", on.get("facets").toString());
        on.remove("facets");
        assertEquals(plain, on, "facets is the only difference");
    }

    // ---------------------------------------------------------------- formatter

    @Test
    void lineShowsTopFiveByCountThenMore() {
        String line = SearchCommand.facetLine(dists(
            values("linux", 812, "redis", 14, "a", 3, "b", 2, "c", 1, "d", 1, "e", 1, "zz", 1),
            values(".c", 700, ".h", 120, ".rst", 6)), null, null);
        assertEquals("Matches by source (chunks, all matches): linux 812, redis 14, a 3, b 2, c 1, +3 more"
            + " | by ext: .c 700, .h 120, .rst 6", line);
    }

    @Test
    void tiesAreOrderedByName() {
        String line = SearchCommand.facetLine(dists(values("b", 5, "a", 5), values()), null, null);
        assertEquals("Matches by source (chunks, all matches): a 5, b 5", line);
    }

    @Test
    void singleValueFacetIsLeftOut() {
        String line = SearchCommand.facetLine(dists(values("linux", 812), values(".c", 700, ".h", 3)), null, null);
        assertEquals("Matches by ext (chunks, all matches): .c 700, .h 3", line);
        assertNull(SearchCommand.facetLine(dists(values("linux", 812), values(".c", 812)), null, null));
    }

    @Test
    void facetFilteredToOneValueIsLeftOut() {
        Map<String, Map<String, Long>> d = dists(values("linux", 8, "redis", 2), values(".c", 7, ".h", 3));
        assertEquals("Matches by ext (chunks, all matches): .c 7, .h 3", SearchCommand.facetLine(d, "linux", null));
        assertEquals("Matches by ext (chunks, all matches): .c 7, .h 3",
            SearchCommand.facetLine(d, "[\"linux\"]", null));
        assertEquals("Matches by source (chunks, all matches): linux 8, redis 2",
            SearchCommand.facetLine(d, null, ".c"));
        assertNull(SearchCommand.facetLine(d, "linux", "c"));
        assertTrue(SearchCommand.facetLine(d, "linux,redis", null).startsWith("Matches by source"),
            "two sources in the filter keep the source facet");
    }

    @Test
    void facetAtTheMeiliValueCapIsLeftOut() {
        Map<String, Long> many = new LinkedHashMap<>();
        for (int i = 0; i < 100; i++) many.put(".e" + i, (long) (i + 1));
        assertNull(SearchCommand.facetLine(dists(values("a", 1), many), null, null),
            "100 values = maxValuesPerFacet reached, top values may be missing");
        many.remove(".e0");
        assertNotNull(SearchCommand.facetLine(dists(values("a", 1), many), null, null));
    }

    @Test
    void noFacetsGiveNoLine() {
        assertNull(SearchCommand.facetLine(null, null, null));
        assertNull(SearchCommand.facetLine(new LinkedHashMap<>(), null, null));
    }

    @Test
    void printResultsWithoutLineIsIdenticalToBefore() {
        List<SearchHit> hits = List.of(new SearchHit(1, "s", "s/a.c", 1, 5, "code", "x", "x", 2));
        ByteArrayOutputStream a = new ByteArrayOutputStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        SearchCommand.printResults(new ConsoleOutput(new PrintStream(a), false), hits, true, null, Map.of());
        SearchCommand.printResults(new ConsoleOutput(new PrintStream(b), false), hits, true, null, Map.of(), null);
        assertEquals(a.toString(), b.toString());
    }

    // ---------------------------------------------------------------- command against a fake Meilisearch

    @Nested
    class Command {
        @TempDir Path tempDir;
        private HttpServer server;
        private volatile String hitsJson = "";
        private volatile String facetJson = "";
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
                boolean facets = body.contains("\"facets\"");
                reply(ex, "{\"hits\":[" + hitsJson + "]" + (facets ? ",\"facetDistribution\":" + facetJson : "")
                    + ",\"processingTimeMs\":1}");
            });
            server.start();
            baos = new ByteArrayOutputStream();
            cli = new LynxIndexCLI();
            cli.initialize();
            cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
            cli.getConfig().meili_host = "http://127.0.0.1:" + server.getAddress().getPort();
            hitsJson = "{\"id\":7,\"source\":\"src\",\"path\":\"src/a.c\",\"start_line\":1,\"end_line\":5,"
                + "\"type\":\"code\",\"content\":\"text 7\"}";
            facetJson = "{\"source\":{\"src\":40,\"other\":2},\"ext\":{\".c\":30,\".h\":12}}";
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

        private String reference() {
            List<SearchHit> expected = SearchCommand.collapseByPath(
                List.of(new SearchHit(7, "src", "src/a.c", 1, 5, "code", "text 7", "text 7")), 20);
            ByteArrayOutputStream ref = new ByteArrayOutputStream();
            SearchCommand.printResults(new ConsoleOutput(new PrintStream(ref), false), expected, true);
            return ref.toString();
        }

        @Test
        void defaultAddsFacetsToTheSingleRequestAndPrintsLineBeforeNext() throws Exception {
            String out = run("search", "x");
            assertEquals(1, bodies.size(), "no extra round trip");
            assertEquals("[\"source\",\"ext\"]", MAPPER.readTree(bodies.get(0)).get("facets").toString());
            String line = "Matches by source (chunks, all matches): src 40, other 2 | by ext: .c 30, .h 12";
            assertTrue(out.contains(line + "\nNext:"), out);
        }

        @Test
        void facetsFalseIsIdenticalToTodaysOutput() throws Exception {
            String out = run("search", "x", "--facets", "false");
            assertFalse(MAPPER.readTree(bodies.get(0)).has("facets"));
            assertEquals(reference(), out);
        }

        @Test
        void sourceFilterDropsTheSourceFacet() throws Exception {
            new Projects(Database.getConnection()).ensureWithRootNode("src", "/x", new Nodes(Database.getConnection()));
            hitsJson = hit(1, "a.c") + "," + hit(2, "b.c") + "," + hit(3, "c.c"); // 3 files: not a weak result (2580)
            String out = run("search", "x", "--source", "src");
            assertTrue(out.contains("Matches by ext (chunks, all matches): .c 30, .h 12\nNext:"), out);
            assertFalse(out.contains("by source"), out);
        }

        @Test
        void globsGiveNoFacetsAndNoLine() throws Exception {
            String out = run("search", "x", "--include_files", "*.c");
            assertFalse(bodies.isEmpty());
            // 2580: the glob search is weak (1 file), so a last request without any filter asks for the counts;
            // the glob requests themselves never carry facets.
            for (String b : bodies.subList(0, bodies.size() - 1)) assertFalse(MAPPER.readTree(b).has("facets"), b);
            assertFalse(out.contains("Matches by"), out);
        }

        @Test
        void zeroHitsGiveNoLine() {
            hitsJson = "";
            String out = run("search", "x");
            assertFalse(out.contains("Matches by"), out);
            assertTrue(out.contains("No results for: x"), out);
        }

        @Test
        void countUsesTheMatchingStrategyOfSearch() throws Exception {
            run("count", "x y");
            assertEquals("frequency", MAPPER.readTree(bodies.get(0)).path("matchingStrategy").asText(), bodies.get(0));
            run("search", "x y");
            assertEquals("frequency", MAPPER.readTree(bodies.get(0)).path("matchingStrategy").asText());
        }
    }

    // ---------------------------------------------------------------- Meili-gated: line equals count

    @Nested
    class Live {
        private final String index = "lynx_facet_test_" + System.currentTimeMillis();
        private MeiliClient client;

        @BeforeEach
        void setUp() throws Exception {
            String key = System.getenv("MEILI_MASTER_KEY");
            client = new MeiliClient(TestMeili.url(), key);
            TestMeili.assumeAvailable(client.isReachable(), "Meilisearch not available at localhost:7700");
            TestMeili.assumeAvailable(client.canAuthenticate(), "Meilisearch authentication failed — set MEILI_MASTER_KEY");
            client.ensureIndexWithSettings(index);
            List<Map<String, Object>> docs = new ArrayList<>();
            long id = 1;
            // "socket" is common (11 docs), "zebrafish" is rare (4): frequency keeps the docs with "zebrafish",
            // Meili's default "last" drops the last word and keeps the docs with "socket"
            for (int i = 0; i < 2; i++) docs.add(doc(id++, "alpha", ".c", "socket zebrafish open " + i));
            docs.add(doc(id++, "alpha", ".h", "zebrafish header"));
            docs.add(doc(id++, "gamma", ".md", "zebrafish notes"));
            for (int i = 0; i < 3; i++) docs.add(doc(id++, "alpha", ".c", "socket bind " + i));
            for (int i = 0; i < 6; i++) docs.add(doc(id++, "beta", ".py", "socket client " + i));
            client.waitForTask(client.addOrUpdateDocuments(index, docs), 30_000);
        }

        @AfterEach
        void tearDown() {
            if (client != null && client.isReachable()) {
                try { client.deleteIndex(index); } catch (Exception ignored) {}
            }
        }

        private Map<String, Object> doc(long id, String source, String ext, String content) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("id", id);
            d.put("source", source);
            d.put("path", source + "/f" + id + ext);
            d.put("filename", "f" + id + ext);
            d.put("ext", ext);
            d.put("type", "code");
            d.put("content", content);
            d.put("start_line", 1);
            d.put("end_line", 1);
            d.put("path_depth", 2);
            return d;
        }

        private void assertLineEqualsCount(String query, String source, String ext) throws Exception {
            String filter = SearchCommand.buildFilter(source, null, ext);
            MeiliClient.SearchPage page = client.searchPage(index, query, filter, List.of(), 100,
                SearchCommand.MATCHING_STRATEGY, SearchCommand.FACETS);
            MeiliClient.FacetResult count = client.queryFacets(index, query, filter, List.of("source", "type", "ext"),
                SearchCommand.MATCHING_STRATEGY);
            Map<String, Map<String, Long>> countDists = new LinkedHashMap<>();
            for (String f : SearchCommand.FACETS) countDists.put(f, count.distributions().get(f));
            assertEquals(countDists, page.facets(), "facet counts of search equal count");
            assertEquals(SearchCommand.facetLine(countDists, source, ext),
                SearchCommand.facetLine(page.facets(), source, ext));
            assertEquals(count.total(), page.facets().get("source").values().stream().mapToLong(Long::longValue).sum());
        }

        @Test
        void facetLineEqualsCountForSameQueryAndFilter() throws Exception {
            assertLineEqualsCount("socket zebrafish", null, null);
            assertLineEqualsCount("socket zebrafish", "alpha", null);
            assertLineEqualsCount("socket zebrafish", "alpha,gamma", null);
            assertLineEqualsCount("socket", null, ".py");
            String line = SearchCommand.facetLine(client.searchPage(index, "socket zebrafish", null, List.of(), 100,
                SearchCommand.MATCHING_STRATEGY, SearchCommand.FACETS).facets(), null, null);
            assertEquals("Matches by source (chunks, all matches): alpha 3, gamma 1 | by ext: .c 2, .h 1, .md 1", line,
                "frequency keeps the docs with only the rarest word (zebrafish)");
            // Meili's default strategy (last) would give a different candidate set: the reason count now passes frequency
            MeiliClient.FacetResult last = client.queryFacets(index, "socket zebrafish", null, List.of("source"));
            assertEquals(11L, last.total());
        }
    }
}
