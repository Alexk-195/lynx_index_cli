// @file_purpose Ticket 3340 tests: MeiliStats (counts, disk size, facets) and MeiliSearch (hits, paging, facets) against a fake Meilisearch: 503, 401, malformed JSON, missing fields
// @keywords MeiliStatsSearchFakeServerTest countDocuments diskSize facetCountsBySource countDocumentsForSource queryFacets search searchPage hits snippet offset 503 malformed fake Meilisearch
import lynxindex.MeiliClient;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Needs no live Meilisearch (runs in test-fast). */
public class MeiliStatsSearchFakeServerTest {

    private FakeMeiliServer fake;
    private MeiliClient client;

    @BeforeEach
    void setUp() throws Exception {
        fake = new FakeMeiliServer();
        client = new MeiliClient(fake.url(), null);
    }

    @AfterEach
    void tearDown() { fake.close(); }

    private static final String HITS = "{\"hits\":["
        + "{\"id\":5,\"source\":\"s\",\"path\":\"a/b.c\",\"start_line\":3,\"end_line\":9,\"type\":\"code\","
        + "\"content\":\"\\nfirst line\\nsecond\",\"_formatted\":{\"content\":\"x\"}},"
        + "{\"id\":6}],"
        + "\"processingTimeMs\":4,\"facetDistribution\":{\"source\":{\"s\":2,\"t\":1},\"type\":{\"code\":3}}}";

    // ---- MeiliStats ----

    @Test
    void countDocuments_readsNumberOfDocuments_andDefaultsToZero() throws Exception {
        fake.route("GET", "/indexes/ix/stats", FakeMeiliServer.Reply.ok("{\"numberOfDocuments\":42}"), FakeMeiliServer.Reply.ok("{}"));
        assertEquals(42, client.countDocuments("ix"));
        assertEquals(0, client.countDocuments("ix"));
    }

    @Test
    void countDocuments_errors_carryIndexAndStatus() {
        fake.route("GET", "/indexes/ix/stats", FakeMeiliServer.Reply.error(404, "index_not_found", "Index `ix` not found."));
        IOException e = assertThrows(IOException.class, () -> client.countDocuments("ix"));
        assertTrue(e.getMessage().contains("Failed to get stats for 'ix': 404") && e.getMessage().contains("index_not_found"), e.getMessage());
        fake.route("GET", "/indexes/ix/stats", FakeMeiliServer.Reply.error(503, "x", "down"));
        assertTrue(assertThrows(IOException.class, () -> client.countDocuments("ix")).getMessage().contains("503"));
        fake.route("GET", "/indexes/ix/stats", FakeMeiliServer.Reply.ok("{\"numberOfDoc"));
        assertTrue(assertThrows(IOException.class, () -> client.countDocuments("ix")).getMessage().contains("unreadable answer"));
    }

    @Test
    void diskSize_readsBothSizes_andDefaultsToZero() throws Exception {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.ok("{\"databaseSize\":1000,\"usedDatabaseSize\":600}"), FakeMeiliServer.Reply.ok("{}"));
        MeiliClient.DiskSize d = client.diskSize();
        assertEquals(1000, d.file());
        assertEquals(600, d.used());
        assertEquals(new MeiliClient.DiskSize(0, 0), client.diskSize());
    }

    @Test
    void diskSize_503_message() {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.error(503, "x", "down"));
        IOException e = assertThrows(IOException.class, () -> client.diskSize());
        assertTrue(e.getMessage().startsWith("Failed to get Meilisearch stats: 503"), e.getMessage());
    }

    @Test
    void facetCountsBySource_sendsFacetQuery_andReadsDistribution() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"facetDistribution\":{\"source\":{\"a\":3,\"b\":1}}}"),
            FakeMeiliServer.Reply.ok("{\"hits\":[]}"));
        assertEquals(Map.of("a", 3L, "b", 1L), client.facetCountsBySource("ix"));
        String body = fake.bodies().get(0);
        assertTrue(body.contains("\"limit\":0") && body.contains("\"facets\":[\"source\"]"), body);
        assertEquals(Map.of(), client.facetCountsBySource("ix"), "no distribution = empty map");
    }

    @Test
    void facetCountsBySource_errors() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.error(403, "invalid_api_key", "bad key"));
        IOException e = assertThrows(IOException.class, () -> client.facetCountsBySource("ix"));
        assertTrue(e.getMessage().contains("facetCountsBySource failed on 'ix': 403"), e.getMessage());
    }

    @Test
    void countDocumentsForSource_sumsTheFilteredFacet_andQuotesTheSource() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"facetDistribution\":{\"source\":{\"a\\\"b\":7}}}"));
        assertEquals(7, client.countDocumentsForSource("ix", "a\"b"));
        assertTrue(fake.bodies().get(0).contains("\"filter\":\"source = "), fake.bodies().get(0));
    }

    @Test
    void queryFacets_readsEveryRequestedFacet_missingOnesAreEmpty() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"facetDistribution\":{\"type\":{\"code\":2,\"doc\":3}}}"));
        MeiliClient.FacetResult r = client.queryFacets("ix", "q", "ext = c", List.of("type", "ext"), "frequency");
        assertEquals(Map.of("code", 2L, "doc", 3L), r.distributions().get("type"));
        assertEquals(Map.of(), r.distributions().get("ext"));
        assertEquals(5, r.total());
        String body = fake.bodies().get(0);
        assertTrue(body.contains("\"matchingStrategy\":\"frequency\"") && body.contains("\"filter\":\"ext = c\""), body);
    }

    @Test
    void queryFacets_nullQuery_blankFilter_andNoStrategy_areOmitted() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{}"));
        client.queryFacets("ix", null, " ", List.of("type"));
        String body = fake.bodies().get(0);
        assertTrue(body.contains("\"q\":\"\"") && !body.contains("filter") && !body.contains("matchingStrategy"), body);
    }

    @Test
    void queryFacets_503_and_malformed() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.error(503, "x", "down"));
        assertTrue(assertThrows(IOException.class, () -> client.queryFacets("ix", "q", null, List.of("type"))).getMessage()
            .contains("queryFacets failed on 'ix': 503"));
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("not json"));
        assertTrue(assertThrows(IOException.class, () -> client.queryFacets("ix", "q", null, List.of("type"))).getMessage()
            .contains("unreadable answer"));
        assertEquals(2, fake.count("POST "), "no retry");
    }

    // ---- MeiliSearch ----

    @Test
    void search_parsesHits_withDefaults_andSnippet() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok(HITS));
        List<MeiliClient.SearchHit> hits = client.search("ix", "foo", "source = \"s\"", 10);
        assertEquals(2, hits.size());
        MeiliClient.SearchHit h = hits.get(0);
        assertEquals(5, h.id());
        assertEquals("s", h.source());
        assertEquals("a/b.c", h.path());
        assertEquals(3, h.startLine());
        assertEquals(9, h.endLine());
        assertEquals("\nfirst line\nsecond", h.content());
        assertNotNull(h.snippet());
        MeiliClient.SearchHit d = hits.get(1);
        assertEquals("", d.source());
        assertEquals("code", d.type(), "missing type defaults to code");
        assertEquals(0, d.startLine());
        String body = fake.bodies().get(0);
        assertTrue(body.contains("\"q\":\"foo\"") && body.contains("\"limit\":10") && body.contains("source = "), body);
    }

    @Test
    void search_noHitsField_isEmptyList() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"processingTimeMs\":1}"));
        assertTrue(client.search("ix", "foo", null, 5).isEmpty());
    }

    @Test
    void search_withOffsetSortDistinct_sendsThemInTheBody() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"hits\":[]}"));
        client.search("ix", "foo", null, List.of("mtime:desc"), 5, 20, "all", "path");
        String body = fake.bodies().get(0);
        assertTrue(body.contains("\"offset\":20") && body.contains("mtime:desc") && body.contains("\"distinct\":\"path\"")
            && body.contains("\"matchingStrategy\":\"all\""), body);
    }

    @Test
    void searchPage_returnsFacetsAndProcessingTime() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok(HITS));
        MeiliClient.SearchPage p = client.searchPage("ix", "foo", null, null, 10, null, List.of("source", "ext"));
        assertEquals(2, p.hits().size());
        assertEquals(4, p.processingTimeMs());
        assertEquals(Map.of("s", 2L, "t", 1L), p.facets().get("source"));
        assertEquals(Map.of(), p.facets().get("ext"));
        assertTrue(fake.bodies().get(0).contains("\"facets\":[\"source\",\"ext\"]"), fake.bodies().get(0));
    }

    @Test
    void searchPage_withoutFacets_hasNullFacets_andMinusOneWhenTimeMissing() throws Exception {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"hits\":[]}"));
        MeiliClient.SearchPage p = client.searchPage("ix", "foo", null, null, 10, null, null);
        assertNull(p.facets());
        assertEquals(-1, p.processingTimeMs());
    }

    @Test
    void search_badFilter400_messageCarriesMeiliText() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.error(400, "invalid_search_filter", "Attribute `zzz` is not filterable"));
        IOException e = assertThrows(IOException.class, () -> client.search("ix", "foo", "zzz = 1", 5));
        assertTrue(e.getMessage().startsWith("Search failed on 'ix': 400"), e.getMessage());
        assertTrue(e.getMessage().contains("not filterable"), e.getMessage());
    }

    @Test
    void search_503_wrongKey_andUnknownIndex_areNotRetried() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.error(503, "x", "busy"));
        assertTrue(assertThrows(IOException.class, () -> client.search("ix", "q", null, 5)).getMessage().contains("503"));
        assertEquals(1, fake.count("POST /indexes/ix/search"));
        assertTrue(assertThrows(IOException.class, () -> client.search("nope", "q", null, 5)).getMessage().contains("404"));
        fake.requireKey("right");
        IOException e = assertThrows(IOException.class, () -> new MeiliClient(fake.url(), "wrong").search("ix", "q", null, 5));
        assertTrue(e.getMessage().contains("403") && e.getMessage().contains("invalid_api_key"), e.getMessage());
    }

    @Test
    void search_malformedAndTruncatedAnswers_areIoExceptions() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok("{\"hits\":[{\"id\":1"));
        IOException e = assertThrows(IOException.class, () -> client.search("ix", "q", null, 5));
        assertTrue(e.getMessage().contains("unreadable answer to POST /indexes/ix/search"), e.getMessage());
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok(HITS).cut());
        assertThrows(IOException.class, () -> client.search("ix", "q", null, 5));
    }

    @Test
    void search_slowServer_timesOut_withReadableMessage() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok(HITS).after(1500));
        MeiliClient fast = new MeiliClient(fake.url(), null, java.time.Duration.ofMillis(200));
        long t0 = System.nanoTime();
        IOException e = assertThrows(IOException.class, () -> fast.search("ix", "q", null, 5));
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1400);
        assertTrue(e.getMessage().contains("did not answer POST /indexes/ix/search within 200 ms"), e.getMessage());
    }
}
