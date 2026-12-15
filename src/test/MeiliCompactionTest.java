// @file_purpose Tests for Meilisearch compaction (ticket 2790): trigger policy, and a compacted index returns the same hits (gated on localhost:7700)
// @keywords compact compaction compactIndex worthCompacting diskSize same hits throwaway index
import lynxindex.MeiliClient;
import lynxindex.MeiliCompaction;
import org.junit.jupiter.api.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class MeiliCompactionTest {

    /** Throwaway index; never the configured live one. */
    private static final String TEST_INDEX = "lynx_compact_test_" + System.currentTimeMillis();
    private static MeiliClient client;

    @BeforeAll
    static void connect() {
        String key = System.getenv("MEILI_MASTER_KEY");
        if (key == null || key.isBlank()) key = "aSampleMasterKey123456";
        client = new MeiliClient(TestMeili.url(), key);
        TestMeili.assumeAvailable(client.isReachable(), "Meilisearch not available at localhost:7700 - skipping");
        TestMeili.assumeAvailable(client.canAuthenticate(), "Meilisearch authentication failed - set MEILI_MASTER_KEY");
    }

    @AfterAll
    static void cleanup() {
        if (client != null && client.isReachable()) {
            try { client.deleteIndex(TEST_INDEX); } catch (Exception ignored) {}
        }
    }

    @Test
    void worthCompacting_threshold_is_ten_percent_of_index() {
        assertFalse(MeiliCompaction.worthCompacting(0, 1000));
        assertFalse(MeiliCompaction.worthCompacting(100, 1000)); // exactly 10%: not more than
        assertTrue(MeiliCompaction.worthCompacting(101, 1000));
        assertTrue(MeiliCompaction.worthCompacting(5, 5));
        assertFalse(MeiliCompaction.worthCompacting(5, 0));
    }

    @Test
    void compactedIndex_returnsSameHitsAndCount() throws Exception {
        client.ensureIndexWithSettings(TEST_INDEX);
        List<Map<String, Object>> docs = new ArrayList<>();
        for (int i = 1; i <= 400; i++) {
            docs.add(doc(i, "compactsrc", "compactsrc/f" + i + ".c",
                "alpha function number " + i + " widget" + (i % 7) + " " + "filler text ".repeat(20)));
        }
        client.waitForTaskNoTimeout(client.addOrUpdateDocuments(TEST_INDEX, docs, 200));
        List<Long> ids = new ArrayList<>();
        for (long i = 201; i <= 400; i++) ids.add(i);
        // Delete half so the file holds freed pages that compaction can reclaim.
        client.waitForTaskNoTimeout(client.deleteDocumentsByIds(TEST_INDEX, ids));

        long countBefore = client.countDocuments(TEST_INDEX);
        List<String> before = hits("widget3 alpha");
        List<String> beforeOther = hits("function number 42");
        assertEquals(200, countBefore);
        assertFalse(before.isEmpty());

        MeiliClient.CompactResult r = client.compactIndex(TEST_INDEX);
        assertTrue(r.taskUid() >= 0);
        assertNotNull(r.preSize());
        assertNotNull(r.postSize());
        MeiliClient.DiskSize size = client.diskSize();
        assertTrue(size.file() > 0 && size.used() > 0 && size.used() <= size.file());

        assertEquals(countBefore, client.countDocuments(TEST_INDEX));
        assertEquals(before, hits("widget3 alpha"));
        assertEquals(beforeOther, hits("function number 42"));
    }

    private static List<String> hits(String query) throws Exception {
        List<String> out = new ArrayList<>();
        for (MeiliClient.SearchHit h : client.search(TEST_INDEX, query, null, 50)) {
            out.add(h.id() + "@" + h.path());
        }
        return out;
    }

    private static Map<String, Object> doc(long id, String source, String path, String content) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", id);
        d.put("type", "code");
        d.put("source", source);
        d.put("path", path);
        d.put("filename", path.substring(path.lastIndexOf('/') + 1));
        d.put("ext", ".c");
        d.put("top_dir", source);
        d.put("path_depth", 2);
        d.put("start_line", 1);
        d.put("end_line", 10);
        d.put("partial", false);
        d.put("start_byte", 0L);
        d.put("size_bytes", (long) content.length());
        d.put("content", content);
        d.put("mtime", null);
        d.put("line_count", null);
        d.put("version", null);
        d.put("version_num", null);
        return d;
    }
}
