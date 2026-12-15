// @file_purpose Integration tests for the verify command: gated on localhost:7700/health.
// @keywords verify facetCountsBySource drainTaskQueue countPendingTasks verify-sync SQLite-vs-Meili
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class VerifyCommandIntegrationTest {

    // Keep ≤ 24 chars so the source name fits in the verify table without truncation
    private static final String TEST_SOURCE = "vsrc_" + System.currentTimeMillis();

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private MeiliClient meili;
    private String indexName;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("verify_integ.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);

        LynxIndexConfiguration cfg = cli.getConfig();
        indexName = cfg.meili_index_name;
        String key = null;
        String keyEnvName = cfg.meili_master_key_env_name;
        if (keyEnvName != null && !keyEnvName.isBlank() && !"None".equalsIgnoreCase(keyEnvName)) {
            key = System.getenv(keyEnvName);
        }
        meili = new MeiliClient(cfg.meili_host, key);

        TestMeili.assumeAvailable(meili.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping verify integration tests");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — set MEILI_MASTER_KEY and retry");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long task = meili.deleteDocumentsByFilter(indexName, "source = \"" + TEST_SOURCE + "\"");
                meili.waitForTask(task, 15_000);
            } catch (Exception ignored) {}
        }
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private Path writeFile(String name, String content) throws Exception {
        Path f = tempDir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    // -------------------------------------------------------------------------
    // verify: no sources in SQLite → reports no sources, exit 0
    // -------------------------------------------------------------------------

    @Test
    void verify_noSources_reportsNoSources() {
        String out = run("verify", "--wait", "false");
        assertTrue(out.toLowerCase().contains("no source"),
            "Should report no sources when SQLite is empty. Got: " + out);
        assertEquals(0, cli.getExitCode(), "Exit code should be 0 when no sources found");
    }

    // -------------------------------------------------------------------------
    // verify: indexed + pushed to Meili → all OK, exit 0
    // -------------------------------------------------------------------------

    @Test
    void verify_indexedAndPushed_allOk() throws Exception {
        Path f = writeFile("hello.c", "int main() { return 0; }\n");
        run("index_file", f.toString(), "--source", TEST_SOURCE);
        run("reindex", "--source", TEST_SOURCE);

        baos.reset();
        cli.initializeArgs(new String[]{"verify", "--source", TEST_SOURCE, "--wait", "true", "--timeout", "60"});
        cli.runNonInteractive();
        String out = baos.toString();

        assertTrue(out.contains(TEST_SOURCE), "Should show source name. Got: " + out);
        assertTrue(out.toLowerCase().contains("ok"), "Should show ok status. Got: " + out);
        assertEquals(0, cli.getExitCode(), "Exit code should be 0 when counts match");
    }

    // -------------------------------------------------------------------------
    // verify: source in SQLite but not in Meili → MISMATCH, exit 1
    // -------------------------------------------------------------------------

    @Test
    void verify_sourceNotIndexedInMeili_mismatch() throws Exception {
        Path f = writeFile("kernel.c", "void foo() {}\nvoid bar() {}\n");
        // Deliberately keep the push out of it — Meili has 0 docs for this source
        run("index_file", f.toString(), "--source", TEST_SOURCE, "--push", "false");

        baos.reset();
        cli.initializeArgs(new String[]{"verify", "--source", TEST_SOURCE, "--wait", "false"});
        cli.runNonInteractive();
        String out = baos.toString();

        assertTrue(out.contains("MISMATCH"), "Should report MISMATCH. Got: " + out);
        assertEquals(1, cli.getExitCode(), "Exit code should be 1 on mismatch");
    }

    // -------------------------------------------------------------------------
    // facetCountsBySource — reads exact counts, never estimatedTotalHits
    // -------------------------------------------------------------------------

    @Test
    void facetCountsBySource_returnsExactCounts() throws Exception {
        meili.ensureIndexWithSettings(indexName);

        // Push 3 docs for TEST_SOURCE
        var docs = new java.util.ArrayList<Map<String, Object>>();
        for (int i = 0; i < 3; i++) {
            docs.add(buildDoc(91000L + i, TEST_SOURCE, TEST_SOURCE + "/f" + i + ".c"));
        }
        long task = meili.addOrUpdateDocuments(indexName, docs);
        meili.waitForTask(task, 30_000);

        Map<String, Long> counts = meili.facetCountsBySource(indexName);
        assertTrue(counts.containsKey(TEST_SOURCE),
            "Should contain " + TEST_SOURCE + ". Got keys: " + counts.keySet());
        assertEquals(3L, counts.get(TEST_SOURCE), "Should have exactly 3 docs");
    }

    // -------------------------------------------------------------------------
    // drainTaskQueue / countPendingTasks — empty queue does not hang
    // -------------------------------------------------------------------------

    @Test
    void drainTaskQueue_emptyQueue_returnsImmediately() throws Exception {
        meili.ensureIndexWithSettings(indexName);
        meili.drainTaskQueue(indexName, 10_000); // must not throw
    }

    @Test
    void countPendingTasks_emptyQueue_returnsZero() throws Exception {
        meili.ensureIndexWithSettings(indexName);
        int pending = meili.countPendingTasks(indexName);
        assertEquals(0, pending, "Pending tasks should be 0 after setup drain");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static Map<String, Object> buildDoc(long id, String source, String path) {
        var doc = new java.util.LinkedHashMap<String, Object>();
        doc.put("id", id);
        doc.put("type", "code");
        doc.put("source", source);
        doc.put("path", path);
        doc.put("filename", Path.of(path).getFileName().toString());
        doc.put("ext", ".c");
        doc.put("top_dir", source);
        doc.put("path_depth", 2);
        doc.put("start_line", 1);
        doc.put("end_line", 10);
        doc.put("partial", false);
        doc.put("start_byte", 0L);
        doc.put("size_bytes", 10L);
        doc.put("content", "int x = " + id + ";");
        doc.put("mtime", null);
        doc.put("line_count", null);
        doc.put("version", null);
        doc.put("version_num", null);
        return doc;
    }
}
