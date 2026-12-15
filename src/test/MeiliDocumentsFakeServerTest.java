// @file_purpose Ticket 3340 tests: MeiliDocuments (push in batches, delete by filter/ids) and task waiting against a fake Meilisearch: 503, 401, failed task, bad JSON, bounded polling
// @keywords MeiliDocumentsFakeServerTest addOrUpdateDocuments deleteDocumentsByFilter deleteDocumentsByIds waitForTask waitForTasks failed task 503 bounded retries fake Meilisearch
import lynxindex.MeiliClient;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Needs no live Meilisearch (runs in test-fast). */
public class MeiliDocumentsFakeServerTest {

    private FakeMeiliServer fake;
    private MeiliClient client;

    @BeforeEach
    void setUp() throws Exception {
        fake = new FakeMeiliServer();
        client = new MeiliClient(fake.url(), null);
        MeiliClient.POLL_INTERVAL_MS = 5;
    }

    @AfterEach
    void tearDown() {
        MeiliClient.POLL_INTERVAL_MS = MeiliClient.DEFAULT_POLL_INTERVAL_MS;
        fake.close();
    }

    private static List<Map<String, Object>> docs(int n) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("id", i);
            d.put("content", "doc " + i);
            l.add(d);
        }
        return l;
    }

    @Test
    void addDocuments_batches_returnLastTaskUid_andPostEachBatch() throws Exception {
        fake.route("POST", "/indexes/ix/documents",
            FakeMeiliServer.Reply.accepted(11), FakeMeiliServer.Reply.accepted(12), FakeMeiliServer.Reply.accepted(13));
        assertEquals(13, client.addOrUpdateDocuments("ix", docs(5), 2));
        assertEquals(3, fake.count("POST /indexes/ix/documents"));
        assertTrue(fake.bodies().get(0).contains("\"doc 0\"") && fake.bodies().get(0).contains("\"doc 1\""));
        assertFalse(fake.bodies().get(0).contains("\"doc 2\""));
    }

    @Test
    void addDocuments_emptyList_sendsNothing_andReturnsMinusOne() throws Exception {
        assertEquals(-1, client.addOrUpdateDocuments("ix", List.of()));
        assertTrue(fake.requests().isEmpty());
    }

    @Test
    void addDocuments_status200WithoutTaskUid_returnsMinusOne() throws Exception {
        fake.route("POST", "/indexes/ix/documents", FakeMeiliServer.Reply.ok("{}"));
        assertEquals(-1, client.addOrUpdateDocuments("ix", docs(1)));
    }

    @Test
    void addDocuments_503_isNotRetried_stopsAtTheFailedBatch_andNamesIndexAndStatus() {
        fake.route("POST", "/indexes/ix/documents",
            FakeMeiliServer.Reply.accepted(1), FakeMeiliServer.Reply.error(503, "service_unavailable", "queue full"));
        IOException e = assertThrows(IOException.class, () -> client.addOrUpdateDocuments("ix", docs(6), 2));
        assertTrue(e.getMessage().contains("Failed to push documents to 'ix'"), e.getMessage());
        assertTrue(e.getMessage().contains("503") && e.getMessage().contains("queue full"), e.getMessage());
        assertEquals(2, fake.count("POST /indexes/ix/documents"), "batch 3 must not be sent after batch 2 failed");
    }

    @Test
    void addDocuments_wrongKey_403_messageReachesTheCaller() {
        fake.requireKey("right");
        MeiliClient bad = new MeiliClient(fake.url(), "wrong");
        IOException e = assertThrows(IOException.class, () -> bad.addOrUpdateDocuments("ix", docs(1)));
        assertTrue(e.getMessage().contains("403") && e.getMessage().contains("invalid_api_key"), e.getMessage());
        assertEquals(1, fake.requests().size());
    }

    @Test
    void addDocuments_malformedJsonAnswer_isReadable() {
        fake.route("POST", "/indexes/ix/documents", FakeMeiliServer.Reply.json(202, "{\"taskUid\":"));
        IOException e = assertThrows(IOException.class, () -> client.addOrUpdateDocuments("ix", docs(1)));
        assertTrue(e.getMessage().contains("unreadable answer to POST /indexes/ix/documents"), e.getMessage());
    }

    @Test
    void addDocuments_truncatedAnswer_isAnIoException() {
        fake.route("POST", "/indexes/ix/documents", FakeMeiliServer.Reply.accepted(3).cut());
        assertThrows(IOException.class, () -> client.addOrUpdateDocuments("ix", docs(1)));
    }

    @Test
    void addDocuments_slowServer_timesOutWithAReadableMessage() {
        fake.route("POST", "/indexes/ix/documents", FakeMeiliServer.Reply.accepted(3).after(1500));
        MeiliClient fast = new MeiliClient(fake.url(), null, java.time.Duration.ofMillis(200));
        IOException e = assertThrows(IOException.class, () -> fast.addOrUpdateDocuments("ix", docs(1)));
        assertTrue(e.getMessage().contains("did not answer POST /indexes/ix/documents within 200 ms"), e.getMessage());
        assertEquals(1, fake.count("POST /indexes/ix/documents"));
    }

    @Test
    void deleteByFilter_sendsFilter_returnsTaskUid() throws Exception {
        fake.route("POST", "/indexes/ix/documents/delete", FakeMeiliServer.Reply.accepted(21));
        assertEquals(21, client.deleteDocumentsByFilter("ix", "source = \"a\""));
        assertTrue(fake.bodies().get(0).contains("source = \\\"a\\\""), fake.bodies().get(0));
    }

    @Test
    void deleteByFilter_invalidFilter400_messageCarriesMeiliText() {
        fake.route("POST", "/indexes/ix/documents/delete",
            FakeMeiliServer.Reply.error(400, "invalid_document_filter", "Attribute `zzz` is not filterable"));
        IOException e = assertThrows(IOException.class, () -> client.deleteDocumentsByFilter("ix", "zzz = 1"));
        assertTrue(e.getMessage().contains("Failed to delete documents by filter in 'ix'"), e.getMessage());
        assertTrue(e.getMessage().contains("400") && e.getMessage().contains("not filterable"), e.getMessage());
    }

    @Test
    void deleteByFilter_noTaskUid_returnsMinusOne() throws Exception {
        fake.route("POST", "/indexes/ix/documents/delete", FakeMeiliServer.Reply.json(202, "{}"));
        assertEquals(-1, client.deleteDocumentsByFilter("ix", "a = 1"));
    }

    @Test
    void deleteByIds_emptyList_sendsNothing() throws Exception {
        assertEquals(-1, client.deleteDocumentsByIds("ix", List.of()));
        assertTrue(fake.requests().isEmpty());
    }

    @Test
    void deleteByIds_postsIds_andReturnsUid() throws Exception {
        fake.route("POST", "/indexes/ix/documents/delete-batch", FakeMeiliServer.Reply.accepted(31));
        assertEquals(31, client.deleteDocumentsByIds("ix", List.of(4L, 5L)));
        assertEquals("[4,5]", fake.bodies().get(0).replace(" ", ""));
    }

    @Test
    void deleteByIds_503_isNotRetried() {
        fake.route("POST", "/indexes/ix/documents/delete-batch", FakeMeiliServer.Reply.error(503, "x", "overloaded"));
        IOException e = assertThrows(IOException.class, () -> client.deleteDocumentsByIds("ix", List.of(1L)));
        assertTrue(e.getMessage().contains("Failed to delete documents by id in 'ix'") && e.getMessage().contains("503"), e.getMessage());
        assertEquals(1, fake.count("POST "));
    }

    // ---- task waiting (MeiliTasks) ----

    @Test
    void waitForTask_enqueuedThenSucceeded_polls() throws Exception {
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.task("enqueued"), FakeMeiliServer.Reply.task("processing"),
            FakeMeiliServer.Reply.task("succeeded"));
        client.waitForTask(7, 5000);
        assertEquals(3, fake.count("GET /tasks/7"));
    }

    @Test
    void waitForTask_failedTask_messageHasUidCodeAndText() {
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.failedTask("invalid_document_id", "Document identifier is bad"));
        IOException e = assertThrows(IOException.class, () -> client.waitForTask(7, 5000));
        assertTrue(e.getMessage().contains("task 7 failed"), e.getMessage());
        assertTrue(e.getMessage().contains("invalid_document_id") && e.getMessage().contains("Document identifier is bad"), e.getMessage());
        assertEquals(1, fake.count("GET /tasks/7"), "a failed task ends the wait at once");
    }

    @Test
    void waitForTask_canceledTask_isReported() {
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.task("canceled"));
        IOException e = assertThrows(IOException.class, () -> client.waitForTask(7, 5000));
        assertTrue(e.getMessage().contains("task 7 was canceled"), e.getMessage());
    }

    @Test
    void waitForTask_neverFinishing_timesOutBounded_withLastStatus() {
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.task("processing"));
        MeiliClient.POLL_INTERVAL_MS = 10;
        long t0 = System.nanoTime();
        IOException e = assertThrows(IOException.class, () -> client.waitForTask(7, 150));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(e.getMessage().contains("Timeout waiting for Meilisearch task 7 after 150ms") && e.getMessage().contains("'processing'"), e.getMessage());
        assertTrue(ms < 1500, "took " + ms);
        assertTrue(fake.count("GET /tasks/7") <= 40, "polls: " + fake.count("GET /tasks/7"));
    }

    @Test
    void waitForTask_503WhilePolling_failsAtOnce_withStatus() {
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.task("enqueued"), FakeMeiliServer.Reply.error(503, "x", "restarting"));
        IOException e = assertThrows(IOException.class, () -> client.waitForTask(7, 5000));
        assertTrue(e.getMessage().contains("Failed to poll task 7") && e.getMessage().contains("503"), e.getMessage());
        assertEquals(2, fake.count("GET /tasks/7"));
    }

    @Test
    void waitForTask_negativeUid_isNoOp() throws Exception {
        client.waitForTask(-1, 100);
        assertTrue(fake.requests().isEmpty());
    }

    @Test
    void waitForTasks_pendingThenDone_reportsProgress_andChecksFailures() throws Exception {
        fake.route("GET", "/tasks",
            FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":1},{\"uid\":2}]}"),
            FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":2}]}"),
            FakeMeiliServer.Reply.ok("{\"results\":[]}"),
            FakeMeiliServer.Reply.ok("{\"results\":[]}"));
        List<Integer> pendingCounts = new ArrayList<>();
        client.waitForTasks(List.of(1L, 2L), 5000, (pending, total) -> pendingCounts.add(pending.size()));
        assertEquals(List.of(2, 1, 0), pendingCounts);
        assertTrue(fake.requests().get(0).contains("statuses=enqueued,processing") && fake.requests().get(0).contains("uids=1,2"));
        assertTrue(fake.requests().get(3).contains("statuses=failed,canceled"));
    }

    @Test
    void waitForTasks_failedTask_isReportedWithUidStatusAndError() {
        fake.route("GET", "/tasks",
            FakeMeiliServer.Reply.ok("{\"results\":[]}"),
            FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":9,\"status\":\"failed\",\"error\":{\"code\":\"index_not_found\"}}]}"));
        IOException e = assertThrows(IOException.class, () -> client.waitForTasks(List.of(9L), 5000));
        assertTrue(e.getMessage().contains("task 9 failed") && e.getMessage().contains("index_not_found"), e.getMessage());
    }

    @Test
    void waitForTasks_stuckTasks_timeOutWithPendingUids_andBoundedPolls() {
        fake.route("GET", "/tasks", FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":4}]}"));
        MeiliClient.POLL_INTERVAL_MS = 10;
        IOException e = assertThrows(IOException.class, () -> client.waitForTasks(List.of(4L), 120));
        assertTrue(e.getMessage().contains("Timeout waiting for 1 of 1 Meilisearch task(s) after 120ms")
            && e.getMessage().contains("[4]"), e.getMessage());
        assertTrue(fake.count("GET /tasks") <= 40, "polls: " + fake.count("GET /tasks"));
    }

    @Test
    void waitForTasks_401_failsAtOnce() {
        fake.requireKey("k");
        IOException e = assertThrows(IOException.class, () -> new MeiliClient(fake.url(), null).waitForTasks(List.of(4L), 1000));
        assertTrue(e.getMessage().contains("Failed to poll tasks: 401"), e.getMessage());
        assertEquals(1, fake.requests().size());
    }

    @Test
    void countPendingTasks_countsResults_andFallsBackToTotal() throws Exception {
        fake.route("GET", "/tasks", FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":1},{\"uid\":2}]}"),
            FakeMeiliServer.Reply.ok("{\"total\":5}"));
        assertEquals(2, client.countPendingTasks("ix"));
        assertEquals(5, client.countPendingTasks("ix"));
        assertTrue(fake.requests().get(0).contains("indexUids=ix"));
    }

    @Test
    void drainTaskQueue_returnsWhenEmpty_andTimesOutBoundedWhenNot() throws Exception {
        fake.route("GET", "/tasks", FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":1}]}"),
            FakeMeiliServer.Reply.ok("{\"results\":[]}"));
        client.drainTaskQueue("ix", 2000);
        fake.route("GET", "/tasks", FakeMeiliServer.Reply.ok("{\"results\":[{\"uid\":1}]}"));
        MeiliClient.POLL_INTERVAL_MS = 10;
        IOException e = assertThrows(IOException.class, () -> client.drainTaskQueue("ix", 100));
        assertTrue(e.getMessage().contains("Timeout draining task queue for index 'ix' after 100ms"), e.getMessage());
    }
}
