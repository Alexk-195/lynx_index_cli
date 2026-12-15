// @file_purpose Tests for multi-source subset filter (ticket 1320): buildFilter unit tests + 2-of-3 integration test
// @keywords parseSources buildSourceClause buildFilter multi-source source-IN escaping comma-separated
import lynxindex.*;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests for ticket 1320: multi-source subset filter support.
 *
 * Unit tests cover buildFilter / buildSourceClause / parseSources for 0/1/N sources and escaping.
 * Integration test indexes three sources and asserts a 2-of-3 subset query returns only those two.
 * Integration tests gate on Meilisearch at localhost:7700 and skip cleanly offline.
 */
@org.junit.jupiter.api.Tag("meili")
public class MultiSourceFilterTest {

    // =========================================================================
    // Unit: parseSources
    // =========================================================================

    @Test
    void parseSources_null_returnsEmpty() {
        assertTrue(SearchCommand.parseSources(null).isEmpty());
    }

    @Test
    void parseSources_blank_returnsEmpty() {
        assertTrue(SearchCommand.parseSources("   ").isEmpty());
    }

    @Test
    void parseSources_single_returnsOneElement() {
        assertEquals(List.of("linux"), SearchCommand.parseSources("linux"));
    }

    @Test
    void parseSources_two_returnsBothTrimmed() {
        assertEquals(List.of("proj_a", "proj_b"), SearchCommand.parseSources("proj_a, proj_b"));
    }

    @Test
    void parseSources_three_returnsAll() {
        assertEquals(List.of("a", "b", "c"), SearchCommand.parseSources("a,b,c"));
    }

    @Test
    void parseSources_trailingComma_ignored() {
        assertEquals(List.of("x"), SearchCommand.parseSources("x,"));
    }

    // =========================================================================
    // Unit: buildSourceClause
    // =========================================================================

    @Test
    void buildSourceClause_empty_returnsBlank() {
        assertTrue(SearchCommand.buildSourceClause(List.of()).isEmpty());
    }

    @Test
    void buildSourceClause_null_returnsBlank() {
        assertTrue(SearchCommand.buildSourceClause(null).isEmpty());
    }

    @Test
    void buildSourceClause_single_usesEquality() {
        assertEquals("source = \"linux\"", SearchCommand.buildSourceClause(List.of("linux")));
    }

    @Test
    void buildSourceClause_two_usesIn() {
        assertEquals("source IN [\"proj_a\", \"proj_b\"]",
            SearchCommand.buildSourceClause(List.of("proj_a", "proj_b")));
    }

    @Test
    void buildSourceClause_three_usesIn() {
        assertEquals("source IN [\"a\", \"b\", \"c\"]",
            SearchCommand.buildSourceClause(List.of("a", "b", "c")));
    }

    @Test
    void buildSourceClause_escapesQuotesAndBackslashes() {
        assertEquals("source IN [\"a\\\"x\", \"b\\\\y\"]",
            SearchCommand.buildSourceClause(List.of("a\"x", "b\\y")));
    }

    // =========================================================================
    // Unit: buildFilter (multi-source via comma-separated string)
    // =========================================================================

    @Test
    void buildFilter_noSources_noSourceClause() {
        String f = SearchCommand.buildFilter((String)null, null, null);
        assertTrue(f.isBlank(), "Expected blank filter; got: " + f);
    }

    @Test
    void buildFilter_singleSource_equalityClause() {
        String f = SearchCommand.buildFilter("linux", null, null);
        assertEquals("source = \"linux\"", f);
    }

    @Test
    void buildFilter_twoSources_inClause() {
        String f = SearchCommand.buildFilter("proj_a,proj_b", null, null);
        assertEquals("source IN [\"proj_a\", \"proj_b\"]", f);
    }

    @Test
    void buildFilter_twoSourcesAndType_combinedWithAnd() {
        String f = SearchCommand.buildFilter("proj_a,proj_b", "code", null);
        assertEquals("source IN [\"proj_a\", \"proj_b\"] AND type = \"code\"", f);
    }

    @Test
    void buildFilter_twoSourcesAndExt_combinedWithAnd() {
        String f = SearchCommand.buildFilter("a,b", null, ".c");
        assertEquals("source IN [\"a\", \"b\"] AND ext = \".c\"", f);
    }

    @Test
    void buildFilter_singleSourceBackwardCompat() {
        String f = SearchCommand.buildFilter("linux", null, null);
        assertEquals("source = \"linux\"", f);
    }

    @Test
    void buildFilter_escaping_injectionSafe() {
        String f = SearchCommand.buildFilter("bad\"name", null, null);
        assertEquals("source = \"bad\\\"name\"", f);
    }

    // =========================================================================
    // Integration: 2-of-3 subset query (gated on Meilisearch)
    // =========================================================================

    private static final String IDX = "lynx_ms_filter_test_" + System.currentTimeMillis();
    private static MeiliClient client;

    @BeforeAll
    static void setUpMeili() throws Exception {
        String key = System.getenv("MEILI_MASTER_KEY");
        if (key == null || key.isBlank()) key = "aSampleMasterKey123456";
        client = new MeiliClient(TestMeili.url(), key);
        TestMeili.assumeAvailable(client.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping integration tests");
        TestMeili.assumeAvailable(client.canAuthenticate(),
            "Meilisearch authentication failed — skipping integration tests");

        client.ensureIndexWithSettings(IDX);

        // Three sources: proj_a, proj_b, proj_c — each with distinct content
        List<Map<String, Object>> docs = List.of(
            doc(8001L, "proj_a", "proj_a/foo.c",  "foobar alpha content"),
            doc(8002L, "proj_b", "proj_b/bar.c",  "foobar bravo content"),
            doc(8003L, "proj_c", "proj_c/baz.c",  "foobar charlie content")
        );
        long task = client.addOrUpdateDocuments(IDX, docs);
        client.waitForTask(task, 15_000);
    }

    @AfterAll
    static void tearDownMeili() {
        if (client != null && client.isReachable()) {
            try { client.deleteIndex(IDX); } catch (Exception ignored) {}
        }
    }

    @Test
    void multiSource_twoOfThree_returnsOnlyThoseTwo() throws Exception {
        String filter = SearchCommand.buildFilter("proj_a,proj_b", null, null);
        List<MeiliClient.SearchHit> hits = client.search(IDX, "foobar", filter, 10);

        assertEquals(2, hits.size(), "Expected exactly 2 hits; got: " + sources(hits));
        assertTrue(hits.stream().allMatch(h -> h.source().equals("proj_a") || h.source().equals("proj_b")),
            "All hits must be from proj_a or proj_b; got: " + sources(hits));
        assertFalse(hits.stream().anyMatch(h -> h.source().equals("proj_c")),
            "proj_c must be excluded; got: " + sources(hits));
    }

    @Test
    void multiSource_singleSource_backwardCompat() throws Exception {
        String filter = SearchCommand.buildFilter("proj_c", null, null);
        List<MeiliClient.SearchHit> hits = client.search(IDX, "foobar", filter, 10);

        assertEquals(1, hits.size(), "Expected 1 hit for proj_c; got: " + sources(hits));
        assertEquals("proj_c", hits.get(0).source());
    }

    @Test
    void multiSource_noFilter_returnsAll() throws Exception {
        List<MeiliClient.SearchHit> hits = client.search(IDX, "foobar", null, 10);
        assertEquals(3, hits.size(), "Expected all 3 hits with no filter; got: " + sources(hits));
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static Map<String, Object> doc(long id, String source, String path, String content) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", id);
        d.put("type", "code");
        d.put("source", source);
        d.put("path", path);
        d.put("filename", Path.of(path).getFileName().toString());
        d.put("ext", ".c");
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

    private static List<String> sources(List<MeiliClient.SearchHit> hits) {
        return hits.stream().map(MeiliClient.SearchHit::source).toList();
    }
}
