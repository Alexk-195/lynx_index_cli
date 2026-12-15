// @file_purpose Integration tests for search command: hit, filter narrowing, date range, empty result — gated on localhost:7700
// @keywords search buildFilter buildSort parseDate yearStart yearEnd collapse-path date-filter mtime distinct-path
import lynxindex.MeiliClient;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
public class SearchCommandTest {

    private static final String TEST_INDEX = "lynx_s_test_" + System.currentTimeMillis();
    private static MeiliClient client;

    @BeforeAll
    static void setUp() throws Exception {
        String key = resolveTestKey();
        client = new MeiliClient(TestMeili.url(), key);
        TestMeili.assumeAvailable(client.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping SearchCommandTest");
        TestMeili.assumeAvailable(client.canAuthenticate(),
            "Meilisearch authentication failed — set MEILI_MASTER_KEY and retry");

        client.ensureIndexWithSettings(TEST_INDEX);

        // 2024-06-15 00:00:00 UTC = 1718409600; 2022-03-01 = 1646092800
        long mtime2024 = 1718409600L;
        long mtime2022 = 1646092800L;

        List<Map<String, Object>> docs = List.of(
            doc(9001L, "proj_a", "proj_a/net/socket.c",     "code",    ".c",
                "int tcp_connect(struct sock *sk, struct sockaddr *addr) { return 0; }", mtime2024),
            doc(9002L, "proj_a", "proj_a/net/udp.c",        "code",    ".c",
                "void udp_send_skb(struct sk_buff *skb, struct flowi4 *fl4) {}", mtime2024),
            doc(9003L, "proj_b", "proj_b/lib/hash.py",      "code",    ".py",
                "def compute_hash(data: bytes) -> str: return hashlib.sha256(data).hexdigest()", mtime2024),
            doc(9004L, "proj_a", "proj_a/docs/readme.md",   "docs",    ".md",
                "This module implements TCP socket creation and management.", mtime2024),
            doc(9005L, "proj_a", "proj_a/books/guide.md",   "book",    ".md",
                "Chapter 1: TCP connection lifecycle and socket programming.", mtime2022),
            doc(9006L, "proj_b", "proj_b/examples/hook.jsx","example", ".jsx",
                "useEffect(() => { fetchUser(id); }, [id]);", mtime2024),
            // Two chunks from the same file — used by collapse tests
            doc(9010L, "collapse_src", "collapse_src/multi.c", "code", ".c",
                "static int alpha_function(int x) { return x + 1; }", mtime2024),
            doc(9011L, "collapse_src", "collapse_src/multi.c", "code", ".c",
                "static int alpha_helper(int y) { return y * 2; }", mtime2024),
            doc(9012L, "collapse_src", "collapse_src/other.c", "code", ".c",
                "static int beta_function(int z) { return z - 1; }", mtime2024)
        );
        long task = client.addOrUpdateDocuments(TEST_INDEX, docs);
        client.waitForTask(task, 15_000);
    }

    @AfterAll
    static void tearDown() {
        if (client != null && client.isReachable()) {
            try { client.deleteIndex(TEST_INDEX); } catch (Exception ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // Integration: basic hit
    // -------------------------------------------------------------------------

    @Test
    void search_returnsHitForMatchingContent() throws Exception {
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "tcp_connect", null, 10);
        assertFalse(hits.isEmpty(), "Expected at least one hit for 'tcp_connect'");
        assertTrue(hits.stream().anyMatch(h -> h.path().contains("socket.c")),
            "Expected socket.c in results; got: " + paths(hits));
    }

    @Test
    void search_hitHasCompactFields() throws Exception {
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "tcp_connect", null, 10);
        assertFalse(hits.isEmpty());
        MeiliClient.SearchHit h = hits.get(0);
        assertEquals(9001L, h.id());
        assertEquals("proj_a", h.source());
        assertTrue(h.startLine() >= 0);
        assertFalse(h.snippet().isBlank(), "Snippet should not be blank");
        assertFalse(h.snippet().contains("\n"), "Snippet must be single-line; got: " + h.snippet());
    }

    // -------------------------------------------------------------------------
    // Integration: filter narrowing
    // -------------------------------------------------------------------------

    @Test
    void search_filterBySource_narrowsResults() throws Exception {
        String filter = SearchCommand.buildFilter("proj_b", null, null);
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "hash", filter, 10);
        assertFalse(hits.isEmpty(), "Expected hits for 'hash' in proj_b");
        assertTrue(hits.stream().allMatch(h -> h.source().equals("proj_b")),
            "All hits should be from proj_b; got: " + paths(hits));
    }

    @Test
    void search_filterByType_code_excludesOtherTypes() throws Exception {
        String filter = SearchCommand.buildFilter(null, "code", null);
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "TCP", filter, 10);
        assertFalse(hits.isEmpty(), "Expected code hits for 'TCP'");
        assertTrue(hits.stream().allMatch(h -> h.type().equals("code")),
            "All hits should have type=code; got types: " + types(hits));
    }

    @Test
    void search_filterByType_docs_returnsOnlyDocs() throws Exception {
        String filter = SearchCommand.buildFilter(null, "docs", null);
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "socket", filter, 10);
        assertFalse(hits.isEmpty(), "Expected at least one docs hit");
        assertTrue(hits.stream().allMatch(h -> h.type().equals("docs")),
            "All hits should have type=docs; got: " + types(hits));
    }

    @Test
    void search_filterByType_example_returnsOnlyExamples() throws Exception {
        String filter = SearchCommand.buildFilter(null, "example", null);
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "useEffect", filter, 10);
        assertFalse(hits.isEmpty(), "Expected at least one example hit");
        assertTrue(hits.stream().allMatch(h -> h.type().equals("example")),
            "All hits should have type=example; got: " + types(hits));
    }

    @Test
    void search_filterByExt_narrowsToExtension() throws Exception {
        String filter = SearchCommand.buildFilter(null, null, ".py");
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "hash", filter, 10);
        assertFalse(hits.isEmpty(), "Expected hits for 'hash' in .py files");
        assertTrue(hits.stream().allMatch(h -> h.path().endsWith(".py")),
            "All hits should be .py files; got: " + paths(hits));
    }

    @Test
    void search_filterByDateAfter_excludesOlderDocs() throws Exception {
        long after2023 = SearchCommand.parseDate("2023-01-01");
        String filter = SearchCommand.buildFilter(null, null, null, after2023, null);
        List<MeiliClient.SearchHit> hits = client.search(TEST_INDEX, "TCP", filter, 10);
        assertFalse(hits.stream().anyMatch(h -> h.path().contains("guide.md")),
            "2022 book should be excluded by date_after filter; got: " + paths(hits));
    }

    // -------------------------------------------------------------------------
    // Integration: empty result
    // -------------------------------------------------------------------------

    @Test
    void search_noMatch_returnsEmptyList() throws Exception {
        List<MeiliClient.SearchHit> hits =
            client.search(TEST_INDEX, "xyzzy_no_such_content_ever_12345", null, 10);
        assertTrue(hits.isEmpty(), "Expected no results for nonsense query");
    }

    // -------------------------------------------------------------------------
    // Unit: buildFilter (3-arg convenience)
    // -------------------------------------------------------------------------

    @Test
    void buildFilter_allNull_returnsBlank() {
        assertTrue(SearchCommand.buildFilter(null, null, null).isBlank());
    }

    @Test
    void buildFilter_sourceOnly() {
        assertEquals("source = \"linux\"", SearchCommand.buildFilter("linux", null, null));
    }

    @Test
    void buildFilter_typeOnly() {
        assertEquals("type = \"docs\"", SearchCommand.buildFilter(null, "docs", null));
    }

    @Test
    void buildFilter_extOnly() {
        assertEquals("ext = \".c\"", SearchCommand.buildFilter(null, null, ".c"));
    }

    @Test
    void buildFilter_extNormalized_addsDot() {
        assertEquals("ext = \".c\"", SearchCommand.buildFilter(null, null, "c"));
    }

    @Test
    void buildFilter_allThree() {
        assertEquals("source = \"linux\" AND type = \"code\" AND ext = \".c\"",
            SearchCommand.buildFilter("linux", "code", ".c"));
    }

    @Test
    void buildFilter_multiSource_usesInOperator() {
        assertEquals("source IN [\"proj_a\", \"proj_b\"]",
            SearchCommand.buildFilter("proj_a,proj_b", null, null));
    }

    // -------------------------------------------------------------------------
    // Unit: buildFilter (5-arg with date range)
    // -------------------------------------------------------------------------

    @Test
    void buildFilter_dateAfterOnly() {
        assertEquals("mtime >= 1700000000",
            SearchCommand.buildFilter(null, null, null, 1700000000L, null));
    }

    @Test
    void buildFilter_dateBeforeOnly() {
        assertEquals("mtime <= 1800000000",
            SearchCommand.buildFilter(null, null, null, null, 1800000000L));
    }

    @Test
    void buildFilter_dateRange() {
        assertEquals("mtime >= 1700000000 AND mtime <= 1800000000",
            SearchCommand.buildFilter(null, null, null, 1700000000L, 1800000000L));
    }

    @Test
    void buildFilter_combined_allParams() {
        assertEquals("source = \"linux\" AND type = \"code\" AND ext = \".c\""
            + " AND mtime >= 1700000000 AND mtime <= 1800000000",
            SearchCommand.buildFilter("linux", "code", ".c", 1700000000L, 1800000000L));
    }

    // -------------------------------------------------------------------------
    // Unit: buildSort
    // -------------------------------------------------------------------------

    @Test
    void buildSort_mtimeDesc_valid() {
        assertEquals(List.of("mtime:desc"), SearchCommand.buildSort("mtime:desc"));
    }

    @Test
    void buildSort_sizeAsc_valid() {
        assertEquals(List.of("size_bytes:asc"), SearchCommand.buildSort("size_bytes:asc"));
    }

    @Test
    void buildSort_nullOrBlank_returnsEmpty() {
        assertTrue(SearchCommand.buildSort(null).isEmpty());
        assertTrue(SearchCommand.buildSort("  ").isEmpty());
    }

    @Test
    void buildSort_invalidField_throws() {
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.buildSort("content:asc"));
    }

    @Test
    void buildSort_invalidDirection_throws() {
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.buildSort("mtime:random"));
    }

    @Test
    void buildSort_missingColon_throws() {
        assertThrows(IllegalArgumentException.class, () -> SearchCommand.buildSort("mtime"));
    }

    // -------------------------------------------------------------------------
    // Unit: parseDate
    // -------------------------------------------------------------------------

    @Test
    void parseDate_isoDate_correctEpoch() {
        assertEquals(1704067200L, SearchCommand.parseDate("2024-01-01"));
    }

    @Test
    void parseDate_epochInteger_passThrough() {
        assertEquals(1735689600L, SearchCommand.parseDate("1735689600"));
    }

    @Test
    void parseDate_isoDatetimeWithZ() {
        assertEquals(1704067200L, SearchCommand.parseDate("2024-01-01T00:00:00Z"));
    }

    @Test
    void parseDate_invalidFormat_throws() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> SearchCommand.parseDate("not-a-date"));
        assertTrue(ex.getMessage().contains("not-a-date"));
    }

    // -------------------------------------------------------------------------
    // Unit: yearStart / yearEnd
    // -------------------------------------------------------------------------

    @Test
    void yearStart_2024_correctEpoch() {
        assertEquals(1704067200L, SearchCommand.yearStart(2024));
    }

    @Test
    void yearEnd_2024_correctEpoch() {
        assertEquals(1735689599L, SearchCommand.yearEnd(2024));
    }

    @Test
    void yearRange_startsBeforeEnds() {
        assertTrue(SearchCommand.yearStart(2024) < SearchCommand.yearEnd(2024));
    }

    // -------------------------------------------------------------------------
    // Integration: collapse (per-query distinct="path")
    // -------------------------------------------------------------------------

    @Test
    void search_collapseTrue_returnsOneHitPerPath() throws Exception {
        String filter = SearchCommand.buildFilter("collapse_src", null, null);
        // "alpha" appears in both chunks of multi.c — without collapse expect ≥2 hits for multi.c
        List<MeiliClient.SearchHit> allHits = client.search(
            TEST_INDEX, "alpha", filter, List.of(), 10, "frequency", null);
        long multiChunkCount = allHits.stream()
            .filter(h -> h.path().contains("multi.c")).count();
        assertTrue(multiChunkCount >= 2,
            "Without collapse, multi.c should produce ≥2 hits; got: " + paths(allHits));

        // With collapse: each path appears at most once
        List<MeiliClient.SearchHit> collapsed = client.search(
            TEST_INDEX, "alpha", filter, List.of(), 10, "frequency", "path");
        List<String> collapsedPaths = paths(collapsed);
        long distinctCount = collapsedPaths.stream().distinct().count();
        assertEquals(collapsedPaths.size(), distinctCount,
            "Collapsed results must have no duplicate paths; got: " + collapsedPaths);
        assertEquals(1, collapsed.size(),
            "Collapse on 'alpha' should return exactly 1 file (multi.c); got: " + collapsedPaths);
    }

    @Test
    void search_collapseInCode_matchesMeiliDistinctPath_andCountsChunks() throws Exception {
        String filter = SearchCommand.buildFilter("collapse_src", null, null);
        for (String q : List.of("alpha", "function")) {
            List<MeiliClient.SearchHit> chunks = client.search(
                TEST_INDEX, q, filter, List.of(), 100, "frequency", null);
            List<MeiliClient.SearchHit> mine = SearchCommand.collapseByPath(chunks, 10);
            List<MeiliClient.SearchHit> meili = client.search(
                TEST_INDEX, q, filter, List.of(), 10, "frequency", "path");
            assertEquals(paths(meili), paths(mine), "same files in same order for '" + q + "'");
            assertEquals(meili.stream().map(MeiliClient.SearchHit::id).toList(),
                mine.stream().map(MeiliClient.SearchHit::id).toList(), "same best chunk per file for '" + q + "'");
        }
        List<MeiliClient.SearchHit> alpha = SearchCommand.collapseByPath(client.search(
            TEST_INDEX, "alpha", filter, List.of(), 100, "frequency", null), 10);
        assertEquals(2, alpha.get(0).matchedChunks(), "both multi.c chunks match 'alpha'");
    }

    @Test
    void search_collapseTrue_limitCountsFiles() throws Exception {
        String filter = SearchCommand.buildFilter("collapse_src", null, null);
        // "function" matches multi.c (chunk 9010) and other.c (chunk 9012)
        // With collapse and limit=1: should return exactly 1 file
        List<MeiliClient.SearchHit> hits = client.search(
            TEST_INDEX, "function", filter, List.of(), 1, "frequency", "path");
        assertEquals(1, hits.size(),
            "With collapse and limit=1, should return exactly 1 file; got: " + paths(hits));
    }

    @Test
    void search_collapseFalse_returnsMultipleChunksPerFile() throws Exception {
        String filter = SearchCommand.buildFilter("collapse_src", null, null);
        // "alpha" appears in both chunks of multi.c — without collapse both should appear
        List<MeiliClient.SearchHit> hits = client.search(
            TEST_INDEX, "alpha", filter, List.of(), 10, "frequency", null);
        long multiCount = hits.stream().filter(h -> h.path().contains("multi.c")).count();
        assertTrue(multiCount >= 2,
            "Without collapse, both chunks of multi.c should appear; got: " + paths(hits));
    }

    // -------------------------------------------------------------------------
    // Unit: extractSnippet (MeiliClient utility, kept here from SearchCodeCommandTest)
    // -------------------------------------------------------------------------

    @Test
    void extractSnippet_returnsFirstNonBlankLine() {
        String snippet = MeiliClient.extractSnippet("\n\n  int foo() { return 0; }\nint bar() {}");
        assertEquals("int foo() { return 0; }", snippet);
    }

    @Test
    void extractSnippet_truncatesLongLine() {
        String long300 = "x".repeat(300);
        String snippet = MeiliClient.extractSnippet(long300);
        assertEquals(250, snippet.length());
        assertTrue(snippet.endsWith("..."));
    }

    @Test
    void extractSnippet_blankContent_returnsEmpty() {
        assertEquals("", MeiliClient.extractSnippet("   \n  \n"));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static Map<String, Object> doc(long id, String source, String path,
                                            String type, String ext, String content, long mtime) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", id);
        d.put("type", type);
        d.put("source", source);
        d.put("path", path);
        d.put("filename", Path.of(path).getFileName().toString());
        d.put("ext", ext);
        d.put("top_dir", source);
        d.put("path_depth", path.split("/").length);
        d.put("start_line", 1);
        d.put("end_line", 5);
        d.put("partial", false);
        d.put("start_byte", 0L);
        d.put("size_bytes", (long) content.length());
        d.put("content", content);
        d.put("mtime", mtime);
        d.put("line_count", null);
        d.put("version", null);
        d.put("version_num", null);
        return d;
    }

    private static List<String> paths(List<MeiliClient.SearchHit> hits) {
        return hits.stream().map(MeiliClient.SearchHit::path).toList();
    }

    private static List<String> types(List<MeiliClient.SearchHit> hits) {
        return hits.stream().map(MeiliClient.SearchHit::type).toList();
    }

    private static String resolveTestKey() {
        String envKey = System.getenv("MEILI_MASTER_KEY");
        if (envKey != null && !envKey.isBlank()) return envKey;
        return "aSampleMasterKey123456";
    }
}
