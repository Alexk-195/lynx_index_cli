// @file_purpose Ticket 3500 tests: MeiliClient.shared, search and count without a health probe, one retry of a stale connection, no retry on timeout or failed status, outage message, against a fake Meilisearch
// @keywords SharedMeiliClientTest MeiliClient.shared health probe retry withRetry isRetryable outage restart frozen server timeout count search fake Meilisearch
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.LynxIndexCLI;
import lynxindex.LynxIndexConfiguration;
import lynxindex.MeiliClient;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Needs no live Meilisearch (runs in test-fast). */
class SharedMeiliClientTest {
    private static final String HITS = "{\"hits\":[{\"id\":7,\"source\":\"src\",\"path\":\"src/a.c\",\"start_line\":1,"
        + "\"end_line\":5,\"type\":\"code\",\"content\":\"text 7\"}],\"processingTimeMs\":1,"
        + "\"facetDistribution\":{\"source\":{\"src\":3},\"type\":{\"code\":3},\"ext\":{\".c\":3}},\"estimatedTotalHits\":3}";

    @TempDir Path tempDir;
    private FakeMeiliServer fake;
    private LynxIndexConfiguration config;

    @BeforeEach
    void setUp() throws Exception {
        fake = new FakeMeiliServer();
        config = new LynxIndexConfiguration();
        config.meili_host = fake.url();
        config.meili_master_key_env_name = "None";
    }

    @AfterEach
    void tearDown() {
        fake.close();
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void sharedReturnsOneClientPerHostAndKey() {
        assertSame(MeiliClient.shared(config), MeiliClient.shared(config));
        LynxIndexConfiguration other = new LynxIndexConfiguration();
        other.meili_host = "http://127.0.0.1:1";
        other.meili_master_key_env_name = "None";
        assertNotSame(MeiliClient.shared(config), MeiliClient.shared(other));
    }

    @Test
    void searchSendsNoHealthProbe() throws Exception {
        fake.route("POST", "/indexes/" + config.meili_index_name + "/search", FakeMeiliServer.Reply.ok(HITS));
        var page = SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null);
        assertEquals(1, page.hits().size());
        assertEquals(0, fake.count("GET /health"), fake.requests().toString());
        assertEquals(1, fake.count("POST /indexes"));
    }

    @Test
    void aCutAnswerIsRetriedOnceOnAFreshConnection() throws Exception {
        fake.route("POST", "/indexes/" + config.meili_index_name + "/search",
            FakeMeiliServer.Reply.ok(HITS).cut(), FakeMeiliServer.Reply.ok(HITS));
        var page = SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null);
        assertEquals(1, page.hits().size());
        assertEquals(2, fake.count("POST /indexes"), fake.requests().toString());
    }

    @Test
    void aSecondFailureIsReportedAfterOneRetryOnly() {
        fake.route("POST", "/indexes/" + config.meili_index_name + "/search", FakeMeiliServer.Reply.ok(HITS).cut());
        IOException e = assertThrows(IOException.class,
            () -> SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null));
        assertTrue(e.getMessage().startsWith("Search error: "), e.getMessage());
        assertEquals(2, fake.count("POST /indexes"));
    }

    @Test
    void aFailedStatusIsNotRetried() {
        fake.route("POST", "/indexes/" + config.meili_index_name + "/search",
            FakeMeiliServer.Reply.error(400, "invalid_search_filter", "bad filter"));
        assertThrows(IOException.class, () -> SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null));
        assertEquals(1, fake.count("POST /indexes"));
    }

    @Test
    void aFrozenServerIsNotRetriedAndNamesTheTimeout() {
        fake.route("POST", "/indexes/ix/search", FakeMeiliServer.Reply.ok(HITS).after(3000));
        MeiliClient quick = new MeiliClient(fake.url(), null, Duration.ofMillis(300));
        IOException e = assertThrows(IOException.class,
            () -> SearchCommand.withRetry(() -> quick.searchPage("ix", "x", null, List.of(), 20, "frequency", null)));
        assertTrue(e.getMessage().contains("did not answer POST /indexes/ix/search within 300 ms"), e.getMessage());
        assertEquals(1, fake.count("POST /indexes"));
    }

    @Test
    void anOutageIsReportedAsNotReachable() {
        fake.close();
        IOException e = assertThrows(IOException.class,
            () -> SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null));
        assertTrue(e.getMessage().startsWith("Meilisearch is not reachable at " + config.meili_host), e.getMessage());
    }

    @Test
    void aRestartedServerIsUsedAgainByTheSharedClient() throws Exception {
        String idx = config.meili_index_name;
        fake.route("POST", "/indexes/" + idx + "/search", FakeMeiliServer.Reply.ok(HITS));
        SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null);
        String url = fake.url();
        int port = Integer.parseInt(url.substring(url.lastIndexOf(':') + 1));
        fake.close(); // outage on the port of the shared client
        assertThrows(IOException.class, () -> SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null));
        try (FakeMeiliServer again = new FakeMeiliServer(port)) {
            again.route("POST", "/indexes/" + idx + "/search", FakeMeiliServer.Reply.ok(HITS));
            assertEquals(1, SearchCommand.runSearchPage(config, "x", null, List.of(), 20, 100, true, null).hits().size());
        }
    }

    @Test
    void countUsesTheSharedClientWithoutAHealthProbeAndReportsAnOutage() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        LynxIndexCLI cli = new LynxIndexCLI();
        cli.initialize();
        fake.route("POST", "/indexes/" + cli.getConfig().meili_index_name + "/search", FakeMeiliServer.Reply.ok(HITS));
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        cli.getConfig().meili_host = fake.url();
        cli.initializeArgs(new String[] {"count", "x"});
        cli.runNonInteractive();
        assertTrue(baos.toString().contains("total matches: 3"), baos.toString());
        assertEquals(0, fake.count("GET /health"));

        fake.close();
        baos.reset();
        cli.initializeArgs(new String[] {"count", "x"});
        cli.runNonInteractive();
        assertTrue(baos.toString().contains("Meilisearch is not reachable at " + cli.getConfig().meili_host), baos.toString());
    }
}
