// @file_purpose Ticket 3510: the search result line says "N of M files" / "N of >=M files" when more files exist than shown; fake Meilisearch HTTP server, window full or not, collapse=false, file globs
// @keywords search result line of M files lower bound exact max_chunks window collapse include_files fake Meilisearch HttpServer footer 3510
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import lynxindex.*;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

public class SearchMoreFilesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir Path tempDir;
    private HttpServer server;
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    /** Ranked chunk paths served by the fake index (offset/limit honoured, filter ignored). */
    private volatile List<String> corpus = List.of();
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", ex -> reply(ex, "{\"status\":\"available\"}"));
        server.createContext("/indexes", ex -> {
            JsonNode body = MAPPER.readTree(ex.getRequestBody().readAllBytes());
            requests.add(body);
            int off = body.path("offset").asInt(0);
            int lim = body.path("limit").asInt(20);
            StringBuilder hits = new StringBuilder();
            List<String> c = corpus;
            for (int i = off; i < Math.min(c.size(), off + lim); i++) {
                if (hits.length() > 0) hits.append(',');
                hits.append("{\"id\":").append(i).append(",\"source\":\"linux\",\"path\":\"").append(c.get(i))
                    .append("\",\"start_line\":1,\"end_line\":9,\"type\":\"code\",\"content\":\"line ").append(i).append("\"}");
            }
            reply(ex, "{\"hits\":[" + hits + "]}");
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

    private static List<String> paths(int n, java.util.function.IntFunction<String> f) {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(f.apply(i));
        return l;
    }

    private String lastFilter() { return requests.get(requests.size() - 1).path("filter").asText(""); }

    // ---- without globs: unchanged ------------------------------------------

    @Test
    void windowNotFull_moreFilesThanLimit_exact() {
        corpus = paths(30, i -> "linux/f" + i + ".c");
        String out = run("search", "x");
        assertTrue(out.contains("20 of 30 files (MATCHES = matched chunks in fetched window)\nNext:"), out);
        assertFalse(out.contains("result(s)"), out);
    }

    @Test
    void windowFull_moreFilesThanLimit_lowerBound() {
        corpus = paths(300, i -> "linux/f" + i + ".c");
        String out = run("search", "x");
        assertTrue(out.contains("20 of >=100 files (MATCHES"), out);
    }

    @Test
    void nothingMore_lineUnchanged() {
        corpus = paths(5, i -> "linux/f" + i + ".c");
        String out = run("search", "x");
        assertTrue(out.contains("5 result(s) (MATCHES = matched chunks in fetched window)"), out);
        assertFalse(out.contains(" files"), out);
    }

    @Test
    void exactlyLimitFiles_lineUnchanged() {
        corpus = paths(20, i -> "linux/f" + i + ".c");
        assertTrue(run("search", "x").contains("20 result(s)"));
    }

    @Test
    void windowFullButNotMoreFilesThanLimit_lineUnchanged() {
        corpus = paths(300, i -> "linux/f" + (i % 3) + ".c");
        assertTrue(run("search", "x").contains("3 result(s)"));
    }

    @Test
    void collapseFalse_lineUnchanged() {
        corpus = paths(300, i -> "linux/f" + i + ".c");
        String out = run("search", "x", "--collapse", "false", "--limit", "10");
        assertTrue(out.contains("10 result(s)"), out);
        assertFalse(out.contains(" files ("), out);
    }

    @Test
    void globs_exhaustedScan_exact() {
        corpus = paths(30, i -> i % 3 == 0 ? "linux/f" + i + ".h" : "linux/f" + i + ".c");
        String out = run("search", "x", "--include_files", "*.c", "--limit", "10");
        assertTrue(out.contains("10 of 20 files (MATCHES"), out);
    }

    @Test
    void globs_scanStoppedEarly_lowerBound() {
        corpus = paths(1000, i -> "linux/f" + i + ".c");
        String out = run("search", "x", "--include_files", "*.c", "--limit", "10", "--max_chunks", "1000");
        assertTrue(out.contains("10 of >=100 files (MATCHES"), out);
    }

    @Test
    void globs_nothingMore_unchanged() {
        corpus = paths(30, i -> i < 5 ? "linux/f" + i + ".c" : "linux/f" + i + ".h");
        String out = run("search", "x", "--include_files", "*.c");
        assertTrue(out.contains("5 result(s)"), out);
    }

    @Test
    void globs_collapseFalse_unchanged() {
        corpus = paths(50, i -> "linux/f" + i + ".c");
        String out = run("search", "x", "--include_files", "*.c", "--collapse", "false", "--limit", "10");
        assertTrue(out.contains("10 result(s)"), out);
    }
}
