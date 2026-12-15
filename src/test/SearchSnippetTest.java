// @file_purpose Tests of the match-centred search SNIPPET (ticket 2330): crop/highlight request body, _formatted snippet extraction, window centring, first-line fallback, fake Meilisearch end to end
// @keywords search snippet _formatted attributesToCrop cropLength highlightPreTag marker window centring fallback fake Meilisearch HttpServer
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

public class SearchSnippetTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String A = "\u0001", B = "\u0002";

    @TempDir Path tempDir;
    private HttpServer server;
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private volatile String hitsJson = "[]";
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", ex -> reply(ex, "{\"status\":\"available\"}"));
        server.createContext("/indexes", ex -> {
            requests.add(MAPPER.readTree(ex.getRequestBody().readAllBytes()));
            reply(ex, "{\"hits\":" + hitsJson + "}");
        });
        server.start();
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        cli.getConfig().meili_host = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        if (Database.isInitialized()) Database.close();
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, String json) throws java.io.IOException {
        byte[] out = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, out.length);
        ex.getResponseBody().write(out);
        ex.close();
    }

    // ---- body builder -------------------------------------------------------

    @Test
    void searchBody_requestsCropAndHighlightOnContent() {
        JsonNode b = MeiliClient.buildSearchBody("kmalloc", null, null, 20, null, null);
        assertEquals("content", b.path("attributesToCrop").get(0).asText());
        assertEquals(50, b.path("cropLength").asInt());
        assertEquals("", b.path("cropMarker").asText("x"));
        assertEquals("content", b.path("attributesToHighlight").get(0).asText());
        assertEquals(A, b.path("highlightPreTag").asText());
        assertEquals(B, b.path("highlightPostTag").asText());
    }

    // ---- extraction ---------------------------------------------------------

    @Test
    void markersAreStrippedAndWhitespaceCollapsed() {
        String s = MeiliClient.extractSnippet("ignored", "  int\n\t" + A + "kmalloc" + B + "(size);\n  return;");
        assertEquals("int kmalloc(size); return;", s);
        assertFalse(s.contains(A) || s.contains(B) || s.contains("\n"));
    }

    @Test
    void windowIsAtMost250AndCentredOnFirstMatch() {
        String pre = "a".repeat(600), post = "z".repeat(600);
        String s = MeiliClient.extractSnippet("c", pre + A + "NEEDLE" + B + post);
        assertEquals(250, s.length());
        int i = s.indexOf("NEEDLE");
        assertTrue(i > 100 && i < 150, "match near the middle, was at " + i);
    }

    @Test
    void windowCentresOnFirstClusterNotLaterMatches() {
        String s = MeiliClient.extractSnippet("c", "a".repeat(400) + A + "AAA" + B + " " + A + "BBB" + B
            + "b".repeat(1000) + A + "FAR" + B);
        assertTrue(s.contains("AAA") && s.contains("BBB"));
        assertFalse(s.contains("FAR"));
    }

    @Test
    void matchNearStart_windowStartsAtTextStart() {
        String s = MeiliClient.extractSnippet("c", A + "foo" + B + "x".repeat(1000));
        assertTrue(s.startsWith("foo"));
        assertEquals(250, s.length());
    }

    @Test
    void shortText_returnedWhole() {
        assertEquals("a foo b", MeiliClient.extractSnippet("c", "a " + A + "foo" + B + " b"));
    }

    @Test
    void fallbackToFirstLine_whenFormattedMissingOrWithoutMarker() {
        assertEquals("first", MeiliClient.extractSnippet("\n  first\nsecond", null));
        assertEquals("first", MeiliClient.extractSnippet("\n  first\nsecond", "second line only"));
    }

    // ---- end to end ---------------------------------------------------------

    @Test
    void search_showsMatchSnippet_inBothModes_andFallsBackWithoutMarker() {
        hitsJson = "[{\"id\":1,\"source\":\"s\",\"path\":\"s/a.c\",\"start_line\":1,\"end_line\":9,\"type\":\"code\","
            + "\"content\":\"header line\\nbody kmalloc call\","
            + "\"_formatted\":{\"content\":\"body \\u0001kmalloc\\u0002 call\"}},"
            + "{\"id\":2,\"source\":\"s\",\"path\":\"s/b.c\",\"start_line\":1,\"end_line\":9,\"type\":\"code\","
            + "\"content\":\"title line\\nother\",\"_formatted\":{\"content\":\"title line other\"}}]";
        for (String collapse : new String[] {"true", "false"}) {
            baos.reset();
            cli.initializeArgs(new String[] {"search", "kmalloc", "--collapse", collapse});
            cli.runNonInteractive();
            String out = baos.toString();
            assertTrue(out.contains("body kmalloc call"), out);
            assertTrue(out.contains("title line"), out);
            assertFalse(out.contains(A) || out.contains(B), "markers must never reach the output");
        }
        assertTrue(requests.get(0).has("attributesToCrop"));
    }
}
