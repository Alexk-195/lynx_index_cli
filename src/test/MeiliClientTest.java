// @file_purpose Unit tests for MeiliClient: request shaping, JSON building, error handling (no real Meili needed)
// @keywords MeiliClient isReachable buildDocumentsJson buildSettingsJson searchableAttributes filterableAttributes sortableAttributes facetCountsBySource
import lynxindex.MeiliClient;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class MeiliClientTest {

    // -------------------------------------------------------------------------
    // isReachable() — closed port returns false, no exception
    // -------------------------------------------------------------------------

    @Test
    void isReachable_closedPort_returnsFalse() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertFalse(client.isReachable(), "Should return false for a port nothing is listening on");
    }

    @Test
    void isReachable_malformedHost_returnsFalse() {
        MeiliClient client = new MeiliClient("http://not-a-real-host-xyz.invalid:7700", null);
        assertFalse(client.isReachable());
    }

    // -------------------------------------------------------------------------
    // buildDocumentsJson — serializes doc list to JSON array
    // -------------------------------------------------------------------------

    @Test
    void buildDocumentsJson_emptyList_producesEmptyArray() throws Exception {
        String json = MeiliClient.buildDocumentsJson(List.of());
        assertEquals("[]", json.trim());
    }

    @Test
    void buildDocumentsJson_singleDoc_containsFields() throws Exception {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", 42L);
        doc.put("type", "code");
        doc.put("source", "linux");
        doc.put("content", "hello world");
        doc.put("partial", false);

        String json = MeiliClient.buildDocumentsJson(List.of(doc));

        assertTrue(json.contains("\"id\""), "JSON must contain id key");
        assertTrue(json.contains("42"), "JSON must contain id value");
        assertTrue(json.contains("\"source\""), "JSON must contain source key");
        assertTrue(json.contains("\"linux\""), "JSON must contain source value");
        assertTrue(json.contains("\"content\""), "JSON must contain content key");
        assertTrue(json.contains("false"), "JSON must contain partial value");
        // Must be a JSON array
        assertTrue(json.trim().startsWith("["), "JSON must start with [");
        assertTrue(json.trim().endsWith("]"), "JSON must end with ]");
    }

    @Test
    void buildDocumentsJson_nullValues_serializedAsJsonNull() throws Exception {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", 1L);
        doc.put("mtime", null);
        doc.put("version", null);

        String json = MeiliClient.buildDocumentsJson(List.of(doc));
        assertTrue(json.contains("null"), "null values should serialize as JSON null");
    }

    // -------------------------------------------------------------------------
    // buildSettingsJson — produces valid settings body for the docs/search_index.md schema
    // -------------------------------------------------------------------------

    @Test
    void buildSettingsJson_containsRequiredAttributes() throws Exception {
        String json = MeiliClient.buildSettingsJson();

        // Searchable
        assertTrue(json.contains("searchableAttributes"), "Must declare searchable attributes");
        assertTrue(json.contains("content"), "content must be searchable");
        assertTrue(json.contains("filename"), "filename must be searchable");
        assertTrue(json.contains("path"), "path must be searchable");

        // Filterable
        assertTrue(json.contains("filterableAttributes"), "Must declare filterable attributes");
        assertTrue(json.contains("type"), "type must be filterable");
        assertTrue(json.contains("source"), "source must be filterable");

        // Sortable
        assertTrue(json.contains("sortableAttributes"), "Must declare sortable attributes");
        assertTrue(json.contains("path_depth"), "path_depth must be sortable");
        assertTrue(json.contains("start_line"), "start_line must be sortable");
        assertTrue(json.contains("mtime"), "mtime must be sortable");
        assertTrue(json.contains("version_num"), "version_num must be sortable/filterable");

        // version_num in filterable list
        // Count occurrences: appears in both filterableAttributes and sortableAttributes
        int count = 0;
        int idx = 0;
        while ((idx = json.indexOf("version_num", idx)) >= 0) { count++; idx++; }
        assertTrue(count >= 2, "version_num should appear in both filterable and sortable lists");

        // Ranking rules present
        assertTrue(json.contains("rankingRules"), "Must declare ranking rules");
    }

    @Test
    void slimDocument_noTopDirNoStartByte_settingsDropTopDirAndPartial() throws Exception {
        var row = new lynxindex.Chunks.ReindexRow(1L, 10L, 20L, 1, 2, true, "proj/a/b.c", 5L, 6L, 2L,
                "proj", "/tmp/proj", "file", null);
        Map<String, Object> doc = lynxindex.commands.ReindexCommand.buildDocument(row, "x");
        assertFalse(doc.containsKey("top_dir"));
        assertFalse(doc.containsKey("start_byte"));
        assertEquals(true, doc.get("partial"), "partial stays (read by scripts/dump_chunks.py)");
        String json = MeiliClient.buildSettingsJson();
        assertFalse(json.contains("top_dir"));
        assertFalse(json.contains("partial"));
    }

    // -------------------------------------------------------------------------
    // partition — batching helper
    // -------------------------------------------------------------------------

    @Test
    void partition_smallerThanBatch_returnsSinglePartition() {
        List<Integer> items = List.of(1, 2, 3);
        List<List<Integer>> batches = MeiliClient.partition(items, 10);
        assertEquals(1, batches.size());
        assertEquals(3, batches.get(0).size());
    }

    @Test
    void partition_exactlyOneBatch_returnsSinglePartition() {
        List<Integer> items = List.of(1, 2, 3, 4, 5);
        List<List<Integer>> batches = MeiliClient.partition(items, 5);
        assertEquals(1, batches.size());
        assertEquals(5, batches.get(0).size());
    }

    @Test
    void partition_twoBatches_splitCorrectly() {
        List<Integer> items = new ArrayList<>();
        for (int i = 0; i < 7; i++) items.add(i);
        List<List<Integer>> batches = MeiliClient.partition(items, 3);
        assertEquals(3, batches.size());           // 3 + 3 + 1
        assertEquals(3, batches.get(0).size());
        assertEquals(3, batches.get(1).size());
        assertEquals(1, batches.get(2).size());
    }

    @Test
    void partition_emptyList_returnsEmpty() {
        List<List<Integer>> batches = MeiliClient.partition(List.of(), 10);
        assertTrue(batches.isEmpty());
    }

    // -------------------------------------------------------------------------
    // buildDeleteByFilterBody — produces correct JSON
    // -------------------------------------------------------------------------

    @Test
    void buildDeleteByFilterBody_sourceName_producesCorrectJson() throws Exception {
        String json = MeiliClient.buildDeleteByFilterBody("source = \"linux\"");
        assertTrue(json.contains("filter"), "Must contain 'filter' key");
        assertTrue(json.contains("linux"), "Must contain the filter value");
    }

    // -------------------------------------------------------------------------
    // buildSearchBody — matchingStrategy and distinct shaping
    // -------------------------------------------------------------------------

    @Test
    void buildSearchBody_frequencyStrategy_includesMatchingStrategy() throws Exception {
        var node = MeiliClient.buildSearchBody("hello", null, null, 10, "frequency", null);
        assertTrue(node.has("matchingStrategy"), "Must include matchingStrategy when set");
        assertEquals("frequency", node.get("matchingStrategy").asText());
        assertFalse(node.has("distinct"), "Must not include distinct when null");
    }

    @Test
    void buildSearchBody_distinctPath_includesDistinct() throws Exception {
        var node = MeiliClient.buildSearchBody("hello", null, null, 10, null, "path");
        assertTrue(node.has("distinct"), "Must include distinct when set");
        assertEquals("path", node.get("distinct").asText());
        assertFalse(node.has("matchingStrategy"), "Must not include matchingStrategy when null");
    }

    @Test
    void buildSearchBody_bothOptions_includesBoth() throws Exception {
        var node = MeiliClient.buildSearchBody("hello", null, null, 10, "frequency", "path");
        assertEquals("frequency", node.get("matchingStrategy").asText());
        assertEquals("path", node.get("distinct").asText());
    }

    @Test
    void buildSearchBody_nullOptions_omitsBoth() throws Exception {
        var node = MeiliClient.buildSearchBody("hello", null, null, 10, null, null);
        assertFalse(node.has("matchingStrategy"), "matchingStrategy must be absent when null");
        assertFalse(node.has("distinct"), "distinct must be absent when null");
    }

    @Test
    void buildSearchBody_limitClamped_staysInRange() throws Exception {
        var lo = MeiliClient.buildSearchBody("q", null, null, 0, null, null);
        assertEquals(1, lo.get("limit").asInt(), "limit must be clamped to minimum 1");
        var hi = MeiliClient.buildSearchBody("q", null, null, 5000, null, null);
        assertEquals(1000, hi.get("limit").asInt(), "limit must be clamped to maximum 1000");
    }

    @Test
    void buildSearchBody_withFilter_includesFilter() throws Exception {
        var node = MeiliClient.buildSearchBody("q", "source = \"linux\"", null, 10, "frequency", null);
        assertTrue(node.has("filter"), "Must include filter when set");
        assertTrue(node.get("filter").asText().contains("linux"));
    }

    // -------------------------------------------------------------------------
    // awaitTerminal — polling loop logic (no real Meili needed)
    // -------------------------------------------------------------------------

    @BeforeEach
    void zeroOutPollInterval() {
        MeiliClient.POLL_INTERVAL_MS = 0;
    }

    @AfterEach
    void restorePollInterval() {
        MeiliClient.POLL_INTERVAL_MS = MeiliClient.DEFAULT_POLL_INTERVAL_MS;
    }

    @Test
    void awaitTerminal_immediateSuccess_noException() throws Exception {
        MeiliClient.awaitTerminal(1L, 5_000, uid -> "succeeded");
    }

    @Test
    void awaitTerminal_eventualSuccess_afterPolling() throws Exception {
        int[] calls = {0};
        MeiliClient.awaitTerminal(2L, 5_000, uid -> {
            calls[0]++;
            return calls[0] < 3 ? "processing" : "succeeded";
        });
        assertEquals(3, calls[0], "Fetcher should have been called 3 times");
    }

    @Test
    void awaitTerminal_failedTask_throwsIoException() {
        var ex = assertThrows(java.io.IOException.class, () ->
            MeiliClient.awaitTerminal(3L, 5_000, uid -> {
                throw new java.io.IOException("Meilisearch task 3 failed: {\"code\":\"bad_doc\"}");
            })
        );
        assertTrue(ex.getMessage().contains("failed"), "Exception message must mention failure");
    }

    @Test
    void awaitTerminal_canceledTask_throwsIoException() {
        var ex = assertThrows(java.io.IOException.class, () ->
            MeiliClient.awaitTerminal(4L, 5_000, uid -> {
                throw new java.io.IOException("Meilisearch task 4 was canceled");
            })
        );
        assertTrue(ex.getMessage().contains("canceled"), "Exception message must mention cancellation");
    }

    @Test
    void awaitTerminal_timeout_throwsTimeoutException() {
        var ex = assertThrows(java.io.IOException.class, () ->
            MeiliClient.awaitTerminal(5L, 1, uid -> "processing")
        );
        assertTrue(ex.getMessage().contains("Timeout") || ex.getMessage().contains("timeout"),
            "Exception message must mention timeout; got: " + ex.getMessage());
    }

    @Test
    void awaitTerminal_noTimeout_succeedsWithoutDeadline() throws Exception {
        int[] calls = {0};
        MeiliClient.awaitTerminal(6L, 0, uid -> {
            calls[0]++;
            return calls[0] < 5 ? "enqueued" : "succeeded";
        });
        assertEquals(5, calls[0], "Should poll until succeeded even without timeout");
    }

    // -------------------------------------------------------------------------
    // facetCountsBySource / drainTaskQueue — unreachable host returns errors
    // -------------------------------------------------------------------------

    @Test
    void facetCountsBySource_unreachable_throwsIoException() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertThrows(java.io.IOException.class, () ->
            client.facetCountsBySource("some_index"));
    }

    @Test
    void countPendingTasks_unreachable_throwsIoException() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertThrows(java.io.IOException.class, () ->
            client.countPendingTasks("some_index"));
    }

    @Test
    void drainTaskQueue_unreachable_throwsIoException() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertThrows(java.io.IOException.class, () ->
            client.drainTaskQueue("some_index", 500));
    }

    // =========================================================================
    // Batched delete helpers — one task for many paths/ids instead of one each
    // =========================================================================

    @Test
    void buildPathInFilter_multiplePaths_producesInExpression() {
        String filter = MeiliClient.buildPathInFilter(
            java.util.List.of("linux/mm/slab.c", "linux/fs/open.c"));
        assertEquals("path IN [\"linux/mm/slab.c\", \"linux/fs/open.c\"]", filter);
    }

    @Test
    void buildPathInFilter_singlePath_stillValid() {
        assertEquals("path IN [\"a/b.c\"]", MeiliClient.buildPathInFilter(java.util.List.of("a/b.c")));
    }

    @Test
    void buildPathInFilter_quotesAndBackslashes_areEscaped() {
        String filter = MeiliClient.buildPathInFilter(java.util.List.of("odd/we\"ird\\name.c"));
        assertEquals("path IN [\"odd/we\\\"ird\\\\name.c\"]", filter);
    }

    @Test
    void buildPathInFilter_emptyList_returnsNull() {
        assertNull(MeiliClient.buildPathInFilter(java.util.List.of()));
    }

    @Test
    void buildDeleteByIdsBody_producesJsonArray() throws Exception {
        assertEquals("[7,8,9]", MeiliClient.buildDeleteByIdsBody(java.util.List.of(7L, 8L, 9L)));
    }

    @Test
    void deleteDocumentsByIds_emptyList_isNoOpWithoutRequest() throws Exception {
        // Unreachable host: an empty id list must not even attempt a call.
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertEquals(-1, client.deleteDocumentsByIds("some_index", java.util.List.of()));
    }

    @Test
    void waitForTasks_emptyList_returnsImmediately() throws Exception {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        client.waitForTasks(java.util.List.of(), 500); // must not throw
        client.waitForTasks(java.util.List.of(-1L), 500); // -1 = "nothing was enqueued"
    }

    @Test
    void waitForTasks_unreachable_throwsIoException() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertThrows(java.io.IOException.class, () ->
            client.waitForTasks(java.util.List.of(1L), 500));
    }

    @Test
    void indexExists_unreachable_throwsIoException() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertThrows(java.io.IOException.class, () -> client.indexExists("some_index"));
    }

    @Test
    void ensureIndexWithSettingsIfNeeded_unreachable_throwsIoException() {
        MeiliClient client = new MeiliClient("http://localhost:19999", null);
        assertThrows(java.io.IOException.class, () ->
            client.ensureIndexWithSettingsIfNeeded("some_index"));
    }
}
