// @file_purpose Ticket 3340 tests: MeiliHttp transport against a fake Meilisearch (auth header, 401/403, connection refused, slow response timeout, malformed and truncated JSON, no retries)
// @keywords MeiliHttpFakeServerTest MeiliHttp isReachable canAuthenticate Bearer 401 403 timeout refused malformed truncated JSON no retry fake Meilisearch
import lynxindex.MeiliClient;
import org.junit.jupiter.api.*;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Needs no live Meilisearch (runs in test-fast). */
public class MeiliHttpFakeServerTest {

    private FakeMeiliServer fake;

    @BeforeEach
    void setUp() throws Exception { fake = new FakeMeiliServer(); }

    @AfterEach
    void tearDown() { fake.close(); }

    private MeiliClient client(String key) { return new MeiliClient(fake.url(), key); }

    private MeiliClient fastClient() { return new MeiliClient(fake.url(), null, Duration.ofMillis(250)); }

    @Test
    void isReachable_true_on200_false_on503() {
        fake.route("GET", "/health", FakeMeiliServer.Reply.ok("{\"status\":\"available\"}"));
        assertTrue(client(null).isReachable());
        fake.route("GET", "/health", FakeMeiliServer.Reply.json(503, "{}"));
        assertFalse(client(null).isReachable());
    }

    @Test
    void isReachable_false_onClosedPort_andNeverThrows() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        assertFalse(new MeiliClient("http://127.0.0.1:" + port, null).isReachable());
        assertFalse(new MeiliClient("http://127.0.0.1:" + port, null).isReachable(Duration.ofMillis(300)));
        assertFalse(new MeiliClient("http://127.0.0.1:" + port, null).canAuthenticate());
    }

    @Test
    void isReachable_withTimeout_returnsFalseOnSlowAnswer_withinTheBudget() {
        fake.route("GET", "/health", FakeMeiliServer.Reply.ok("{}").after(1500));
        long t0 = System.nanoTime();
        assertFalse(client(null).isReachable(Duration.ofMillis(200)));
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1200, "probe must be cut off at its own timeout");
    }

    @Test
    void canAuthenticate_distinguishesRightKey_wrongKey_noKey_whileHealthStaysReachable() {
        fake.requireKey("secret")
            .route("GET", "/health", FakeMeiliServer.Reply.ok("{}"))
            .route("GET", "/version", FakeMeiliServer.Reply.ok("{\"pkgVersion\":\"1.12.0\"}"));
        assertTrue(client("secret").canAuthenticate());
        assertFalse(client("wrong").canAuthenticate());
        assertFalse(client(null).canAuthenticate());
        assertTrue(client("wrong").isReachable(), "health needs no key: up but not authorised");
    }

    @Test
    void authorizationHeader_isBearerKey_andAbsentForNullOrBlankKey() {
        fake.route("GET", "/health", FakeMeiliServer.Reply.ok("{}"));
        client("abc").isReachable();
        client(null).isReachable();
        client("  ").isReachable();
        assertEquals(List.of("Bearer abc"), fake.authHeaders().subList(0, 1));
        assertNull(fake.authHeaders().get(1));
        assertNull(fake.authHeaders().get(2));
    }

    @Test
    void hostWithTrailingSlash_isNormalised() {
        fake.route("GET", "/health", FakeMeiliServer.Reply.ok("{}"));
        assertTrue(new MeiliClient(fake.url() + "/", null).isReachable());
        assertEquals("GET /health", fake.requests().get(0));
    }

    @Test
    void connectionRefused_messageNamesHost() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); }
        IOException e = assertThrows(IOException.class, () -> new MeiliClient("http://127.0.0.1:" + port, null).indexExists("x"));
        assertTrue(e.getMessage().contains("Meilisearch unreachable at http://127.0.0.1:" + port), e.getMessage());
        assertTrue(e.getMessage().contains("connection refused"), e.getMessage());
    }

    @Test
    void slowResponse_becomesIoExceptionNamingHostRequestAndLimit() {
        fake.route("GET", "/indexes/x", FakeMeiliServer.Reply.ok("{}").after(1500));
        IOException e = assertThrows(IOException.class, () -> fastClient().indexExists("x"));
        assertTrue(e.getMessage().contains(fake.url()), e.getMessage());
        assertTrue(e.getMessage().contains("GET /indexes/x"), e.getMessage());
        assertTrue(e.getMessage().contains("250 ms"), e.getMessage());
        assertEquals(1, fake.count("GET /indexes/x"), "a timeout is not retried");
    }

    @Test
    void serverError503_isNotRetried_andReachesTheCaller() {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.error(503, "internal", "busy"));
        IOException e = assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(e.getMessage().contains("503") && e.getMessage().contains("busy"), e.getMessage());
        assertEquals(1, fake.count("GET /stats"));
    }

    @Test
    void wrongKey_message_carriesStatusAndMeiliText() {
        fake.requireKey("secret");
        IOException e = assertThrows(IOException.class, () -> client("nope").diskSize());
        assertTrue(e.getMessage().contains("403") && e.getMessage().contains("invalid_api_key"), e.getMessage());
        IOException e2 = assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(e2.getMessage().contains("401") && e2.getMessage().contains("missing_authorization_header"), e2.getMessage());
    }

    @Test
    void htmlBodyOn200_isReportedAsUnreadableAnswer_notAJacksonDump() {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.ok("<html><body>Bad gateway from proxy</body></html>"));
        IOException e = assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(e.getMessage().contains("unreadable answer to GET /stats"), e.getMessage());
        assertTrue(e.getMessage().contains("(status 200)"), e.getMessage());
        assertTrue(e.getMessage().contains("Bad gateway"), e.getMessage());
        assertFalse(e.getMessage().contains("Unexpected character"), "no raw Jackson message");
    }

    @Test
    void emptyBodyOn200_isReportedAsUnreadableAnswer() {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.ok(""));
        IOException e = assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(e.getMessage().contains("unreadable answer to GET /stats"), e.getMessage());
    }

    @Test
    void hugeBadBody_isCutInTheMessage() {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.ok("<" + "x".repeat(5000)));
        IOException e = assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(e.getMessage().length() < 500, "message length " + e.getMessage().length());
        assertTrue(e.getMessage().contains("..."));
    }

    @Test
    void truncatedBody_isAnIoException() {
        fake.route("GET", "/stats", FakeMeiliServer.Reply.ok("{\"databaseSize\":10,\"usedDa").cut());
        assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(fake.count("GET /stats") <= 2, "the JDK client retries an idempotent GET at most once");
    }

    @Test
    void unknownRoute_404_reachesTheCaller() {
        IOException e = assertThrows(IOException.class, () -> client(null).diskSize());
        assertTrue(e.getMessage().contains("404") && e.getMessage().contains("route_not_found"), e.getMessage());
    }

    @Test
    void interruptedThread_doesNotSwallowTheInterrupt_inTimeoutProbe() {
        fake.route("GET", "/health", FakeMeiliServer.Reply.ok("{}").after(1000));
        Thread.currentThread().interrupt();
        try {
            assertFalse(client(null).isReachable(Duration.ofSeconds(5)));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
