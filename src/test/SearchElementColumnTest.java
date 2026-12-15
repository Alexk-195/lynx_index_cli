// @file_purpose Command-level tests of the IN column of search hits (enclosing element, ticket 2560) against a fake Meilisearch: Java hit shows the element, non-element files unchanged, collapse vs no collapse, one statement per page
// @keywords SearchElementColumnTest IN column enclosing printResults collapseByPath HttpServer Meilisearch ByteIdentical /indexes
import com.sun.net.httpserver.HttpServer;
import lynxindex.*;
import lynxindex.MeiliClient.SearchHit;
import lynxindex.commands.SearchCommand;
import lynxindex.parsing.Element;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class SearchElementColumnTest {

    @TempDir Path tempDir;
    private HttpServer server;
    private volatile String hitsJson = "";
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private long projectId;
    private long rootId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Projects.Entry p = new Projects(Database.getConnection()).ensureWithRootNode("src", "/x", new Nodes(Database.getConnection()));
        projectId = p.id();
        rootId = p.rootNodeId();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", ex -> reply(ex, "{\"status\":\"available\"}"));
        server.createContext("/indexes", ex -> {
            ex.getRequestBody().readAllBytes();
            reply(ex, "{\"hits\":[" + hitsJson + "]}");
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

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private long file(String path, List<Element> elements) throws Exception {
        long f = new Nodes(Database.getConnection())
            .addOrUpdate(projectId, rootId, Nodes.TYPE_FILE, path, 10L, 1L).entry().id();
        if (!elements.isEmpty()) new Elements(Database.getConnection()).insertAll(f, elements);
        return f;
    }

    private long chunk(long f, int start, int end) throws Exception {
        return new Chunks(Database.getConnection()).add(f, 0, 1, start, end, false).id();
    }

    private static String json(long id, String path, int start, int end) {
        return "{\"id\":" + id + ",\"source\":\"src\",\"path\":\"" + path + "\",\"start_line\":" + start
            + ",\"end_line\":" + end + ",\"type\":\"code\",\"content\":\"text " + id + "\"}";
    }

    private static Element el(String kind, String name, int start, int end, Integer parent) {
        return new Element(kind, name, null, start, end, null, null, null, parent);
    }

    private long uploader() throws Exception {
        return file("src/Uploader.java", List.of(
            el("ns", "com.acme", 1, 1, null),
            el("cls", "com.acme.Uploader", 3, 40, null),
            el("mth", "com.acme.Uploader.send(File)", 5, 15, 1),
            el("mth", "com.acme.Uploader.close()", 20, 30, 1)));
    }

    @Test
    void javaHitShowsEnclosingElementInInColumn() throws Exception {
        long u = uploader();
        long c = chunk(u, 6, 18);
        hitsJson = json(c, "src/Uploader.java", 6, 18);
        String out = run("search", "send");
        assertTrue(out.contains("IN"), out);
        assertTrue(out.contains("mth com.acme.Uploader.send(File)"), out);
        assertFalse(out.contains("signature") || out.contains("doc"), out);
    }

    @Test
    void resultsWithoutAnyElementAreByteIdenticalToPlainPrintResults() throws Exception {
        long plain = file("src/notes.txt", List.of());
        long c = chunk(plain, 1, 5);
        hitsJson = json(c, "src/notes.txt", 1, 5);
        String out = run("search", "x");
        List<SearchHit> expected = SearchCommand.collapseByPath(
            List.of(new SearchHit(c, "src", "src/notes.txt", 1, 5, "code", "text " + c, "text " + c)), 20);
        ByteArrayOutputStream ref = new ByteArrayOutputStream();
        SearchCommand.printResults(new ConsoleOutput(new PrintStream(ref), false), expected, true, null,
            java.util.Map.of(), SearchCommand.fileUids(expected), null);
        assertEquals(ref.toString(), out);
        assertFalse(out.contains(" IN "), "no IN column when no hit has an element");
    }

    @Test
    void mixedPageHasInColumnWithEmptyCellForNonElementFile() throws Exception {
        long u = uploader();
        long cj = chunk(u, 6, 18);
        long plain = file("src/notes.txt", List.of());
        long cp = chunk(plain, 1, 5);
        hitsJson = json(cj, "src/Uploader.java", 6, 18) + "," + json(cp, "src/notes.txt", 1, 5);
        String out = run("search", "x");
        assertTrue(out.contains("mth com.acme.Uploader.send(File)"), out);
        assertTrue(out.contains("src/notes.txt"), out);
        assertEquals(1, out.split("mth com.acme", -1).length - 1, out);
    }

    @Test
    void collapseShowsTheElementOfTheBestRankedChunkOnly() throws Exception {
        long u = uploader();
        long first = chunk(u, 22, 28);   // close(), ranked first
        long second = chunk(u, 6, 12);   // send(), ranked second
        hitsJson = json(first, "src/Uploader.java", 22, 28) + "," + json(second, "src/Uploader.java", 6, 12);
        String collapsed = run("search", "x");
        assertTrue(collapsed.contains("mth com.acme.Uploader.close()"), collapsed);
        assertFalse(collapsed.contains("send(File)"), collapsed);
        String all = run("search", "x", "--collapse", "false");
        assertTrue(all.contains("close()") && all.contains("send(File)"), "each chunk shows its own element: " + all);
    }

    @Test
    void namespaceOnlyChunkShowsNothing() throws Exception {
        long u = uploader();
        long c = chunk(u, 1, 2);
        hitsJson = json(c, "src/Uploader.java", 1, 2);
        String out = run("search", "x");
        assertFalse(out.contains(" IN "), out);
        assertFalse(out.contains("com.acme"), out);
    }

    @Test
    void searchRunsOneElementQueryPerPageNotPerHit() throws Exception {
        long u = uploader();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            long c = chunk(u, 6 + i, 18);
            sb.append(i == 0 ? "" : ",").append(json(c, "src/Uploader.java", 6 + i, 18));
        }
        hitsJson = sb.toString();
        long before = HitElements.queriesRun();
        String out = run("search", "x", "--collapse", "false");
        assertEquals(6, out.split("mth com.acme.Uploader.send\\(File\\)", -1).length - 1, out);
        assertEquals(1, HitElements.queriesRun() - before, "one query for the whole page of 6 hits");
        before = HitElements.queriesRun();
        run("search", "x");   // collapsed: still one query
        assertEquals(1, HitElements.queriesRun() - before);
    }

    @Test
    void noHitsRunsNoElementQuery() {
        hitsJson = "";
        long before = HitElements.queriesRun();
        run("search", "x");
        assertEquals(0, HitElements.queriesRun() - before);
    }
}
