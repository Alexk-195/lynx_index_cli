// @file_purpose Ticket 3340 tests: MeiliIndexAdmin (exists, ensure with settings, compare settings, compact, delete) against a fake Meilisearch: 503, 401, failed tasks, malformed JSON
// @keywords MeiliIndexAdminFakeServerTest indexExists ensureIndexWithSettings ensureIndexWithSettingsIfNeeded compactIndex deleteIndex index_already_exists failed task 503 fake Meilisearch
import lynxindex.MeiliClient;
import org.junit.jupiter.api.*;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Needs no live Meilisearch (runs in test-fast). */
public class MeiliIndexAdminFakeServerTest {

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

    private static FakeMeiliServer.Reply succeeded() { return FakeMeiliServer.Reply.task("succeeded"); }

    @Test
    void indexExists_200_true_404_false() throws Exception {
        fake.route("GET", "/indexes/ix", FakeMeiliServer.Reply.ok("{\"uid\":\"ix\"}"));
        assertTrue(client.indexExists("ix"));
        fake.route("GET", "/indexes/ix", FakeMeiliServer.Reply.error(404, "index_not_found", "no"));
        assertFalse(client.indexExists("ix"));
    }

    @Test
    void indexExists_503_and_401_throwWithStatus() {
        fake.route("GET", "/indexes/ix", FakeMeiliServer.Reply.error(503, "x", "down"));
        IOException e = assertThrows(IOException.class, () -> client.indexExists("ix"));
        assertTrue(e.getMessage().contains("Unexpected status querying index 'ix': 503"), e.getMessage());
        fake.requireKey("k");
        IOException e2 = assertThrows(IOException.class, () -> client.indexExists("ix"));
        assertTrue(e2.getMessage().contains("401"), e2.getMessage());
        assertEquals(2, fake.count("GET /indexes/ix"), "no retry");
    }

    @Test
    void ensureIndexWithSettings_createsThenAppliesSettings_waitingForBothTasks() throws Exception {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", succeeded());
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.accepted(7));
        client.ensureIndexWithSettings("ix");
        assertEquals("POST /indexes", fake.requests().get(0));
        assertTrue(fake.bodies().get(0).contains("\"uid\":\"ix\"") && fake.bodies().get(0).contains("\"primaryKey\":\"id\""));
        assertTrue(fake.requests().contains("PATCH /indexes/ix/settings"));
        assertTrue(fake.bodies().get(fake.requests().indexOf("PATCH /indexes/ix/settings")).contains("searchableAttributes"));
        assertEquals(2, fake.count("GET /tasks/7"));
    }

    @Test
    void ensureIndexWithSettings_alreadyExistsTask_isTreatedAsSuccess() throws Exception {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.failedTask("index_already_exists", "exists"), succeeded());
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.accepted(7));
        client.ensureIndexWithSettings("ix");
        assertEquals(1, fake.count("PATCH "));
    }

    @Test
    void ensureIndexWithSettings_status409_isTreatedAsSuccess() throws Exception {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.error(409, "index_already_exists", "exists"));
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.json(200, "{}"));
        client.ensureIndexWithSettings("ix");
        assertEquals(1, fake.count("PATCH "));
    }

    @Test
    void ensureIndexWithSettings_creationTaskFailsOtherwise_messageHasCode_andSettingsAreNotSent() {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.failedTask("invalid_index_uid", "bad uid"));
        IOException e = assertThrows(IOException.class, () -> client.ensureIndexWithSettings("ix"));
        assertTrue(e.getMessage().contains("task 7 failed") && e.getMessage().contains("invalid_index_uid"), e.getMessage());
        assertEquals(0, fake.count("PATCH "));
    }

    @Test
    void ensureIndexWithSettings_create503_throwsOnce() {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.error(503, "x", "unavailable"));
        IOException e = assertThrows(IOException.class, () -> client.ensureIndexWithSettings("ix"));
        assertTrue(e.getMessage().contains("Unexpected status creating index 'ix': 503"), e.getMessage());
        assertEquals(1, fake.requests().size());
    }

    @Test
    void ensureIndexWithSettings_settingsTaskFailed_messageNamesTheIndexAndTheSettingsUpdate() {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", succeeded());
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.accepted(8));
        fake.route("GET", "/tasks/8", FakeMeiliServer.Reply.failedTask("invalid_settings", "bad ranking rule"));
        IOException e = assertThrows(IOException.class, () -> client.ensureIndexWithSettings("ix"));
        assertTrue(e.getMessage().startsWith("Settings update of index 'ix': "), e.getMessage());
        assertTrue(e.getMessage().contains("invalid_settings"), e.getMessage());
    }

    @Test
    void ensureIndexWithSettings_settingsPatch400_isReported() {
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.error(409, "index_already_exists", "x"));
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.error(400, "bad", "nope"));
        IOException e = assertThrows(IOException.class, () -> client.ensureIndexWithSettings("ix"));
        assertTrue(e.getMessage().contains("Failed to apply settings to 'ix': 400"), e.getMessage());
    }

    @Test
    void ensureIndexWithSettings_wrongKey_403_atTheFirstRequest() {
        fake.requireKey("k");
        IOException e = assertThrows(IOException.class, () -> new MeiliClient(fake.url(), "bad").ensureIndexWithSettings("ix"));
        assertTrue(e.getMessage().contains("403"), e.getMessage());
        assertEquals(1, fake.requests().size());
    }

    @Test
    void ifNeeded_settingsMatch_isOneGet_andReturnsFalse() throws Exception {
        fake.route("GET", "/indexes/ix/settings", FakeMeiliServer.Reply.ok(lynxindex.MeiliClient.buildSettingsJson()));
        assertFalse(client.ensureIndexWithSettingsIfNeeded("ix"));
        assertEquals(1, fake.requests().size());
    }

    @Test
    void ifNeeded_settingsDiffer_patches_andReturnsTrue() throws Exception {
        fake.route("GET", "/indexes/ix/settings", FakeMeiliServer.Reply.ok("{\"searchableAttributes\":[\"x\"]}"));
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.json(200, "{}"));
        assertTrue(client.ensureIndexWithSettingsIfNeeded("ix"));
        assertEquals(1, fake.count("PATCH "));
    }

    @Test
    void ifNeeded_404_createsTheIndex() throws Exception {
        fake.route("GET", "/indexes/ix/settings", FakeMeiliServer.Reply.error(404, "index_not_found", "no"));
        fake.route("POST", "/indexes", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", succeeded());
        fake.route("PATCH", "/indexes/ix/settings", FakeMeiliServer.Reply.json(200, "{}"));
        assertTrue(client.ensureIndexWithSettingsIfNeeded("ix"));
        assertEquals(1, fake.count("POST /indexes"));
    }

    @Test
    void ifNeeded_503_malformedAnd_truncatedAnswers_areReadableErrors() {
        fake.route("GET", "/indexes/ix/settings", FakeMeiliServer.Reply.error(503, "x", "busy"));
        IOException e = assertThrows(IOException.class, () -> client.ensureIndexWithSettingsIfNeeded("ix"));
        assertTrue(e.getMessage().contains("Failed to read settings of index 'ix': 503"), e.getMessage());
        fake.route("GET", "/indexes/ix/settings", FakeMeiliServer.Reply.ok("{\"searchableAttr"));
        IOException e2 = assertThrows(IOException.class, () -> client.ensureIndexWithSettingsIfNeeded("ix"));
        assertTrue(e2.getMessage().contains("unreadable answer to GET /indexes/ix/settings"), e2.getMessage());
        fake.route("GET", "/indexes/ix/settings", FakeMeiliServer.Reply.ok("{\"searchableAttributes\":[\"a\"").cut());
        assertThrows(IOException.class, () -> client.ensureIndexWithSettingsIfNeeded("ix"));
        assertEquals(0, fake.count("PATCH "), "a broken answer must not trigger a settings rewrite");
    }

    @Test
    void compactIndex_postsWaits_andReadsSizes() throws Exception {
        fake.route("POST", "/indexes/ix/compact", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.ok(
            "{\"uid\":7,\"status\":\"succeeded\",\"details\":{\"preCompactionSize\":\"72 KiB\",\"postCompactionSize\":\"40 KiB\"}}"));
        MeiliClient.CompactResult r = client.compactIndex("ix");
        assertEquals(7, r.taskUid());
        assertEquals("72 KiB", r.preSize());
        assertEquals("40 KiB", r.postSize());
    }

    @Test
    void compactIndex_errors_are_reported() {
        fake.route("POST", "/indexes/ix/compact", FakeMeiliServer.Reply.error(503, "x", "busy"));
        IOException e = assertThrows(IOException.class, () -> client.compactIndex("ix"));
        assertTrue(e.getMessage().contains("Failed to compact index 'ix': 503"), e.getMessage());
        fake.route("POST", "/indexes/ix/compact", FakeMeiliServer.Reply.json(202, "{}"));
        IOException e2 = assertThrows(IOException.class, () -> client.compactIndex("ix"));
        assertTrue(e2.getMessage().contains("returned no task uid"), e2.getMessage());
        fake.route("POST", "/indexes/ix/compact", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", FakeMeiliServer.Reply.failedTask("no_space", "disk full"));
        IOException e3 = assertThrows(IOException.class, () -> client.compactIndex("ix"));
        assertTrue(e3.getMessage().contains("no_space"), e3.getMessage());
    }

    @Test
    void deleteIndex_202waits_404isFine_otherStatusThrows() throws Exception {
        fake.route("DELETE", "/indexes/ix", FakeMeiliServer.Reply.accepted(7));
        fake.route("GET", "/tasks/7", succeeded());
        client.deleteIndex("ix");
        assertEquals(1, fake.count("GET /tasks/7"));
        fake.route("DELETE", "/indexes/ix", FakeMeiliServer.Reply.error(404, "index_not_found", "no"));
        client.deleteIndex("ix");
        fake.route("DELETE", "/indexes/ix", FakeMeiliServer.Reply.error(503, "x", "busy"));
        IOException e = assertThrows(IOException.class, () -> client.deleteIndex("ix"));
        assertTrue(e.getMessage().contains("Failed to delete index 'ix': 503"), e.getMessage());
    }
}
