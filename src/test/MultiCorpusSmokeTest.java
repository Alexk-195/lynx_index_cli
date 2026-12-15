// @file_purpose End-to-end smoke: index_file(--type docs/example) → reindex → search(--type) — gated on localhost:7700
// @keywords index_file reindex search --type docs book example type-propagation node_type Nodes.TYPE_BOOK
import lynxindex.*;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Multi-corpus smoke: proves that documents indexed with --type docs/book/example propagate
 * through the full pipeline (index_file → SQLite → reindex → Meilisearch) and are retrievable
 * by search --type with type and filter constraints.
 *
 * Also validates that the IndexFileCommand type bug fix is in place: prior to the fix,
 * --type docs/example were silently stored as node_type=file, causing them to appear as
 * type=code in Meilisearch and miss the type filters.
 *
 * Gated on Meilisearch at localhost:7700; skips cleanly offline.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class MultiCorpusSmokeTest {

    private static final String SOURCE_DOCS     = "smoke_docs_"     + System.currentTimeMillis();
    private static final String SOURCE_EXAMPLES = "smoke_examples_" + System.currentTimeMillis();

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private MeiliClient meili;
    private String indexName;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("smoke.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);

        LynxIndexConfiguration cfg = cli.getConfig();
        indexName = cfg.meili_index_name;

        String key = resolveTestKey(cfg);
        meili = new MeiliClient(cfg.meili_host, key);

        TestMeili.assumeAvailable(meili.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping MultiCorpusSmokeTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping MultiCorpusSmokeTest");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long t1 = meili.deleteDocumentsByFilter(indexName, "source = \"" + SOURCE_DOCS + "\"");
                meili.waitForTask(t1, 15_000);
            } catch (Exception ignored) {}
            try {
                long t2 = meili.deleteDocumentsByFilter(indexName, "source = \"" + SOURCE_EXAMPLES + "\"");
                meili.waitForTask(t2, 15_000);
            } catch (Exception ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // Docs corpus: index_file --type docs → reindex → search --type docs
    // -------------------------------------------------------------------------

    @Test
    void docs_indexAndSearch_returnsHitAndExcludesCode() throws Exception {
        // Create tiny fixture files
        Path docsDir = tempDir.resolve("docs_fixture");
        Files.createDirectory(docsDir);

        Path apiDoc = docsDir.resolve("api_reference.md");
        Files.writeString(apiDoc,
            "# HTTP API Reference\n\n" +
            "## GET /users\n\nReturns a JSON array of user objects.\n\n" +
            "## POST /users\n\nCreates a new user. Body: {name, email}.\n");

        Path bookDoc = docsDir.resolve("http_guide.md");
        Files.writeString(bookDoc,
            "# HTTP Guide\n\n" +
            "Chapter 1: HTTP is a stateless application-layer protocol.\n" +
            "HTTP/1.1 introduced persistent connections and chunked transfer encoding.\n");

        Path codeFile = docsDir.resolve("server.py");
        Files.writeString(codeFile,
            "from flask import Flask, jsonify\napp = Flask(__name__)\n" +
            "@app.route('/users')\ndef users(): return jsonify([])\n");

        // Index all three files with their respective types
        run("index_file", apiDoc.toString(),  "--source", SOURCE_DOCS, "--type", "docs");
        run("index_file", bookDoc.toString(), "--source", SOURCE_DOCS, "--type", "book");
        run("index_file", codeFile.toString(),"--source", SOURCE_DOCS, "--type", "code");

        // Push to Meilisearch
        String reindexOut = run("reindex", "--source", SOURCE_DOCS);
        assertTrue(reindexOut.contains("Pushed") || reindexOut.contains("Reindexed"),
            "Reindex should push docs. Got: " + reindexOut);

        waitForHits("HTTP", SearchCommand.buildFilter(SOURCE_DOCS, "docs", null));

        // search --type docs should return only docs, not book or code
        String docsFilter = SearchCommand.buildFilter(SOURCE_DOCS, "docs", null);
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "HTTP", docsFilter, 10);

        assertFalse(hits.isEmpty(), "search --type docs should return hits for 'HTTP'");
        assertTrue(hits.stream().allMatch(h -> h.type().equals("docs")),
            "All hits must be docs; got: " + hitTypes(hits));
        assertFalse(hits.stream().anyMatch(h -> h.type().equals("code")),
            "Code file must be excluded by type=docs filter; got: " + hitTypes(hits));
        assertTrue(hits.stream().anyMatch(h -> h.path().contains("api_reference")),
            "api_reference.md must appear in search --type docs results; got: " + hitPaths(hits));
    }

    @Test
    void docs_yearFilter_narrowsToCorrectYear() throws Exception {
        Path docsDir = tempDir.resolve("docs_year_fixture");
        Files.createDirectory(docsDir);

        Path doc = docsDir.resolve("spec.md");
        Files.writeString(doc, "# REST Specification\nRESTful HTTP API design principles.\n");

        run("index_file", doc.toString(), "--source", SOURCE_DOCS, "--type", "docs");
        run("reindex", "--source", SOURCE_DOCS);
        waitForHits("REST", SearchCommand.buildFilter(SOURCE_DOCS, "docs", null));

        // Year filter covering today should return a hit; year 2000 should not
        int currentYear = java.time.Year.now().getValue();
        long start = SearchCommand.yearStart(currentYear);
        long end   = SearchCommand.yearEnd(currentYear);
        String filter = SearchCommand.buildFilter(SOURCE_DOCS, "docs", null, start, end);
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "REST", filter, 10);
        assertFalse(hits.isEmpty(), "Year=" + currentYear + " filter should find current-year docs");

        long oldStart = SearchCommand.yearStart(2000);
        long oldEnd   = SearchCommand.yearEnd(2000);
        String oldFilter = SearchCommand.buildFilter(SOURCE_DOCS, "docs", null, oldStart, oldEnd);
        List<MeiliClient.SearchHit> oldHits = meili.search(indexName, "REST", oldFilter, 10);
        assertTrue(oldHits.isEmpty(), "Year=2000 filter should exclude current-year docs");
    }

    // -------------------------------------------------------------------------
    // Examples corpus: index_file --type example → reindex → search --type example
    // -------------------------------------------------------------------------

    @Test
    void examples_indexAndSearch_returnsHitAndExcludesCode() throws Exception {
        Path exDir = tempDir.resolve("examples_fixture");
        Files.createDirectory(exDir);

        Path hookEx = exDir.resolve("react_hooks.jsx");
        Files.writeString(hookEx,
            "// React useEffect example\n" +
            "useEffect(() => {\n  fetchUser(userId);\n}, [userId]);\n");

        Path codeFile = exDir.resolve("react_impl.js");
        Files.writeString(codeFile,
            "export function useEffect(effect, deps) {\n  // internal impl\n}\n");

        run("index_file", hookEx.toString(),   "--source", SOURCE_EXAMPLES, "--type", "example");
        run("index_file", codeFile.toString(), "--source", SOURCE_EXAMPLES, "--type", "code");

        String reindexOut = run("reindex", "--source", SOURCE_EXAMPLES);
        assertTrue(reindexOut.contains("Pushed") || reindexOut.contains("Reindexed"),
            "Reindex should push docs. Got: " + reindexOut);

        waitForHits("useEffect React", SearchCommand.buildFilter(SOURCE_EXAMPLES, "example", null));

        String filter = SearchCommand.buildFilter(SOURCE_EXAMPLES, "example", null);
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "useEffect React", filter, 10);

        assertFalse(hits.isEmpty(), "search --type example should return hits for 'useEffect React'");
        assertTrue(hits.stream().allMatch(h -> h.type().equals("example")),
            "All hits must be examples; got: " + hitTypes(hits));
        assertFalse(hits.stream().anyMatch(h -> h.type().equals("code")),
            "Code file must be excluded by type=example filter; got: " + hitTypes(hits));
        assertTrue(hits.stream().anyMatch(h -> h.path().contains("react_hooks")),
            "react_hooks.jsx must appear in search --type example results; got: " + hitPaths(hits));
    }

    @Test
    void examples_sourceFilter_narrowsResults() throws Exception {
        Path exDir = tempDir.resolve("examples_src_fixture");
        Files.createDirectory(exDir);

        Path ex1 = exDir.resolve("vue_component.vue");
        Files.writeString(ex1, "const count = ref(0);\nfunction increment() { count.value++; }\n");

        run("index_file", ex1.toString(), "--source", SOURCE_EXAMPLES, "--type", "example");
        run("reindex", "--source", SOURCE_EXAMPLES);
        waitForHits("count", SearchCommand.buildFilter(SOURCE_EXAMPLES, "example", null));

        // Source filter should return hits for this source
        String filterMatch = SearchCommand.buildFilter(SOURCE_EXAMPLES, "example", null);
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "count", filterMatch, 10);
        assertFalse(hits.isEmpty(), "Expected hits for source=" + SOURCE_EXAMPLES);

        // Different source should return no hits
        String filterOther = SearchCommand.buildFilter("nonexistent_src_xyz", "example", null);
        List<MeiliClient.SearchHit> none = meili.search(indexName, "count", filterOther, 10);
        assertTrue(none.isEmpty(), "Different source should return no hits");
    }

    // -------------------------------------------------------------------------
    // Type propagation: index_file --type stores correct node_type in SQLite
    // -------------------------------------------------------------------------

    @Test
    void typeMapping_indexFileStoredCorrectNodeType() throws Exception {
        Path docsDir = tempDir.resolve("typemapping_fixture");
        Files.createDirectory(docsDir);

        // Index one file of each non-default type
        Path bookFile = docsDir.resolve("book.md");
        Path exFile   = docsDir.resolve("example.py");
        Path docsFile = docsDir.resolve("docs.txt");
        Files.writeString(bookFile, "Book content: introduction to algorithms.\n");
        Files.writeString(exFile,   "def fibonacci(n): return n if n <= 1 else fibonacci(n-1) + fibonacci(n-2)\n");
        Files.writeString(docsFile, "API docs: function signatures and return values.\n");

        String srcBook = SOURCE_DOCS + "_bk";
        String srcEx   = SOURCE_EXAMPLES + "_ex";
        String srcDocs = SOURCE_DOCS + "_dc";

        run("index_file", bookFile.toString(), "--source", srcBook, "--type", "book");
        run("index_file", exFile.toString(),   "--source", srcEx,   "--type", "example");
        run("index_file", docsFile.toString(), "--source", srcDocs, "--type", "docs");

        // Verify node_type in SQLite
        Nodes nodes = new Nodes(Database.getConnection());
        Nodes.Entry bookNode = nodes.findByPath(srcBook + "/book.md");
        Nodes.Entry exNode   = nodes.findByPath(srcEx   + "/example.py");
        Nodes.Entry docsNode = nodes.findByPath(srcDocs + "/docs.txt");

        assertNotNull(bookNode, "book.md node should be indexed");
        assertNotNull(exNode,   "example.py node should be indexed");
        assertNotNull(docsNode, "docs.txt node should be indexed");

        assertEquals(Nodes.TYPE_BOOK,    bookNode.typeId(), "book file should have TYPE_BOOK");
        assertEquals(Nodes.TYPE_EXAMPLE, exNode.typeId(),   "example file should have TYPE_EXAMPLE");
        assertEquals(Nodes.TYPE_DOCS,    docsNode.typeId(), "docs file should have TYPE_DOCS");

        // Cleanup extra sources from Meili
        if (meili.isReachable()) {
            for (String src : new String[]{srcBook, srcEx, srcDocs}) {
                try {
                    meili.deleteDocumentsByFilter(indexName, "source = \"" + src + "\"");
                } catch (Exception ignored) {}
            }
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static List<String> hitTypes(List<MeiliClient.SearchHit> hits) {
        return hits.stream().map(MeiliClient.SearchHit::type).toList();
    }

    private static List<String> hitPaths(List<MeiliClient.SearchHit> hits) {
        return hits.stream().map(MeiliClient.SearchHit::path).toList();
    }

    private static String resolveTestKey(LynxIndexConfiguration cfg) {
        String envName = cfg.meili_master_key_env_name;
        if (envName != null && !envName.isBlank() && !"None".equalsIgnoreCase(envName)) {
            String k = System.getenv(envName);
            if (k != null && !k.isBlank()) return k;
        }
        String fallback = System.getenv("MEILI_MASTER_KEY");
        return (fallback != null && !fallback.isBlank()) ? fallback : "aSampleMasterKey123456";
    }

    /** Polls until the index returns at least one hit for the query (replaces fixed sleeps after a reindex, ticket 2985). */
    private void waitForHits(String query, String filter) throws InterruptedException {
        TestWait.waitUntil("hits for '" + query + "' in " + indexName, () -> {
            try {
                return !meili.search(indexName, query, filter, 10).isEmpty();
            } catch (Exception e) {
                return false;
            }
        }, 20, 25);
    }
}
