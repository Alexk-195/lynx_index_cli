// @file_purpose Integration tests for MeiliClient: index config, document push, filter-delete — gated on localhost:7700/health
// @keywords addOrUpdateDocuments deleteDocumentsByFilter ensureIndexWithSettings mtime version_num range-filter countDocuments
import lynxindex.MeiliClient;
import org.junit.jupiter.api.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class MeiliIntegrationTest {

    // Unique index per test run so parallel CI runs don't collide
    private static final String TEST_INDEX = "lynx_index_integ_" + System.currentTimeMillis();
    private static MeiliClient client;

    @BeforeAll
    static void checkMeiliAvailable() {
        String key = resolveTestKey();
        client = new MeiliClient(TestMeili.url(), key);
        TestMeili.assumeAvailable(client.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping integration tests");
        // Also verify we can authenticate (health needs no auth but index ops do)
        TestMeili.assumeAvailable(client.canAuthenticate(),
            "Meilisearch is up but authentication failed — set MEILI_MASTER_KEY and retry");
    }

    @AfterAll
    static void cleanup() {
        if (client != null && client.isReachable()) {
            try { client.deleteIndex(TEST_INDEX); } catch (Exception ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // ensureIndexWithSettings — idempotent
    // -------------------------------------------------------------------------

    @Test
    void ensureIndexWithSettings_idempotent() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);
        client.ensureIndexWithSettings(TEST_INDEX); // must not throw on second call
    }

    // -------------------------------------------------------------------------
    // addOrUpdateDocuments
    // -------------------------------------------------------------------------

    @Test
    void addDocuments_singleBatch_accepted() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);

        List<Map<String, Object>> docs = List.of(
            buildDoc(1001L, "integ_src", "integ_src/alpha.c", "content alpha"),
            buildDoc(1002L, "integ_src", "integ_src/beta.c",  "content beta")
        );
        long taskId = client.addOrUpdateDocuments(TEST_INDEX, docs);
        client.waitForTask(taskId, 15_000);
    }

    @Test
    void addDocuments_multipleFullBatches_allAccepted() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);

        // 150 docs — forces at least two batches with default batch size
        List<Map<String, Object>> docs = new ArrayList<>();
        for (int i = 0; i < 150; i++) {
            docs.add(buildDoc(2000L + i, "batch_src", "batch_src/f" + i + ".c", "line " + i));
        }
        long lastTaskId = client.addOrUpdateDocuments(TEST_INDEX, docs);
        client.waitForTask(lastTaskId, 30_000);

        // cleanup
        long del = client.deleteDocumentsByFilter(TEST_INDEX, "source = \"batch_src\"");
        client.waitForTask(del, 10_000);
    }

    // -------------------------------------------------------------------------
    // deleteDocumentsByFilter — no stale docs after deletion
    // -------------------------------------------------------------------------

    @Test
    void deleteByFilter_removesMatchingDocsOnly() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);

        // Add docs for two sources
        List<Map<String, Object>> docs = List.of(
            buildDoc(3001L, "del_src_a", "del_src_a/x.c", "x content"),
            buildDoc(3002L, "del_src_a", "del_src_a/y.c", "y content"),
            buildDoc(3003L, "del_src_b", "del_src_b/z.c", "z content")
        );
        long addTask = client.addOrUpdateDocuments(TEST_INDEX, docs);
        client.waitForTask(addTask, 15_000);

        long before = client.countDocuments(TEST_INDEX);
        assertTrue(before >= 3, "Should have at least the 3 just-added docs; got " + before);

        // Delete only del_src_a
        long delTask = client.deleteDocumentsByFilter(TEST_INDEX, "source = \"del_src_a\"");
        client.waitForTask(delTask, 10_000);

        long after = client.countDocuments(TEST_INDEX);
        // 2 del_src_a docs removed; del_src_b remains
        assertEquals(before - 2, after,
            "Exactly 2 del_src_a docs should have been removed");

        // cleanup del_src_b
        long del2 = client.deleteDocumentsByFilter(TEST_INDEX, "source = \"del_src_b\"");
        client.waitForTask(del2, 10_000);
    }

    // -------------------------------------------------------------------------
    // Range query: mtime filter narrows results
    // -------------------------------------------------------------------------

    @Test
    void rangeFilter_mtimeAfter_narrowsResults() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);

        long oldMtime  = 1_000_000_000L; // year 2001
        long newMtime  = 1_700_000_000L; // year 2023
        long threshold = 1_500_000_000L; // year 2017

        List<Map<String, Object>> docs = List.of(
            buildDocWithMtime(8001L, "range_src", "range_src/old.c", "content old", oldMtime),
            buildDocWithMtime(8002L, "range_src", "range_src/new.c", "content new", newMtime)
        );
        long addTask = client.addOrUpdateDocuments(TEST_INDEX, docs);
        client.waitForTask(addTask, 15_000);

        // Without filter: both docs should appear for the word "content"
        List<MeiliClient.SearchHit> all = client.search(TEST_INDEX, "content",
            "source = \"range_src\"", 10);
        assertTrue(all.size() >= 2, "Both docs should be found without mtime filter; got " + all.size());

        // With mtime filter: only the new doc
        String filter = "source = \"range_src\" AND mtime >= " + threshold;
        List<MeiliClient.SearchHit> filtered = client.search(TEST_INDEX, "content", filter, 10);
        assertFalse(filtered.isEmpty(), "Expected at least one result after mtime >= " + threshold);
        assertTrue(filtered.stream().allMatch(h -> h.path().contains("new")),
            "Only new.c should match the mtime filter; got: "
            + filtered.stream().map(MeiliClient.SearchHit::path).toList());

        // cleanup
        long del = client.deleteDocumentsByFilter(TEST_INDEX, "source = \"range_src\"");
        client.waitForTask(del, 10_000);
    }

    @Test
    void rangeFilter_versionNum_narrowsResults() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);

        // version_num: React 17 = 17_000_000, React 18 = 18_000_000
        List<Map<String, Object>> docs = List.of(
            buildDocWithVersion(8101L, "ver_src", "ver_src/react17.js",
                "react example v17", 17_000_000L, "17.0.0"),
            buildDocWithVersion(8102L, "ver_src", "ver_src/react18.js",
                "react example v18", 18_000_000L, "18.0.0")
        );
        long addTask = client.addOrUpdateDocuments(TEST_INDEX, docs);
        client.waitForTask(addTask, 15_000);

        // Filter to version >= 18.0.0
        String filter = "source = \"ver_src\" AND version_num >= 18000000";
        List<MeiliClient.SearchHit> filtered = client.search(TEST_INDEX, "react", filter, 10);
        assertFalse(filtered.isEmpty(), "Expected react18 doc to match version_num >= 18000000");
        assertTrue(filtered.stream().allMatch(h -> h.path().contains("react18")),
            "Only react18 should match; got: "
            + filtered.stream().map(MeiliClient.SearchHit::path).toList());

        // cleanup
        long del = client.deleteDocumentsByFilter(TEST_INDEX, "source = \"ver_src\"");
        client.waitForTask(del, 10_000);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static Map<String, Object> buildDoc(long id, String source, String path, String content) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("type", "code");
        doc.put("source", source);
        doc.put("path", path);
        doc.put("filename", Path.of(path).getFileName().toString());
        doc.put("ext", ".c");
        doc.put("top_dir", source);
        doc.put("path_depth", 2);
        doc.put("start_line", 1);
        doc.put("end_line", 10);
        doc.put("partial", false);
        doc.put("start_byte", 0L);
        doc.put("size_bytes", (long) content.length());
        doc.put("content", content);
        doc.put("mtime", null);
        doc.put("line_count", null);
        doc.put("version", null);
        doc.put("version_num", null);
        return doc;
    }

    private static Map<String, Object> buildDocWithMtime(long id, String source, String path,
                                                          String content, long mtime) {
        Map<String, Object> doc = buildDoc(id, source, path, content);
        doc.put("mtime", mtime);
        return doc;
    }

    private static Map<String, Object> buildDocWithVersion(long id, String source, String path,
                                                            String content, long versionNum,
                                                            String version) {
        Map<String, Object> doc = buildDoc(id, source, path, content);
        doc.put("ext", ".js");
        doc.put("version_num", versionNum);
        doc.put("version", version);
        return doc;
    }

    /**
     * Reads the master key from MEILI_MASTER_KEY env var.
     * Falls back to the known local dev prototype key so tests run out-of-the-box
     * against a local throw-away instance (see the developer manual, chapter 03).
     * Production deployments must set the env var explicitly.
     */
    private static String resolveTestKey() {
        String envKey = System.getenv("MEILI_MASTER_KEY");
        if (envKey != null && !envKey.isBlank()) return envKey;
        return "aSampleMasterKey123456"; // local prototype dev key (see ~/meilisearch-selfhosted)
    }
}
