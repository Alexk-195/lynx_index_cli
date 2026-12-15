// @file_purpose Integration tests for index_file --push: chunks reach Meilisearch without a separate reindex — gated on localhost:7700
// @keywords index_file push --push Meilisearch documents reindex stale-documents searchable
import lynxindex.*;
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
 * Verifies that {@code index_file} pushes the file's chunks to Meilisearch in the same run
 * (no follow-up {@code reindex} needed), that {@code --push false} writes SQLite only, and
 * that a re-index leaves no stale Meili documents behind.
 *
 * Gated on Meilisearch at localhost:7700; skips cleanly offline.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class IndexFilePushTest {

    private static final String SOURCE = "push_it_" + System.currentTimeMillis();

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private MeiliClient meili;
    private String indexName;
    private Chunks chunks;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("push.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);

        LynxIndexConfiguration cfg = cli.getConfig();
        indexName = cfg.meili_index_name;

        meili = new MeiliClient(cfg.meili_host, resolveTestKey(cfg));
        chunks = new Chunks(Database.getConnection());

        TestMeili.assumeAvailable(meili.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping IndexFilePushTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping IndexFilePushTest");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long t = meili.deleteDocumentsByFilter(indexName, "source = \"" + SOURCE + "\"");
                meili.waitForTask(t, 15_000);
            } catch (Exception ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // Default: push happens without a separate reindex
    // -------------------------------------------------------------------------

    @Test
    void indexFile_byDefault_documentsAreSearchableWithoutReindex() throws Exception {
        Path f = writeFile("pushed.c", "int lynx_push_marker(void) { return 1; }\n");
        run("index_file", f.toString(), "--source", SOURCE);

        List<MeiliClient.SearchHit> hits = meili.search(indexName, "lynx_push_marker",
            "source = \"" + SOURCE + "\"", 10);
        assertFalse(hits.isEmpty(),
            "index_file should push to Meili by default; got no hits");
    }

    @Test
    void indexFile_byDefault_pushesEveryChunkOfTheFile() throws Exception {
        Path f = writeFile("allchunks.c", "int lynx_all_chunks(void) { return 2; }\n");
        run("index_file", f.toString(), "--source", SOURCE);

        String nodePath = SOURCE + "/allchunks.c";
        int sqliteChunks = chunks.listByPath(nodePath).size();
        assertTrue(sqliteChunks > 0, "Fixture should produce at least one chunk");
        assertEquals(sqliteChunks, docCountForPath(nodePath),
            "Every SQLite chunk of the file should be present in Meili");
    }

    // -------------------------------------------------------------------------
    // --push false: SQLite only
    // -------------------------------------------------------------------------

    @Test
    void indexFile_pushFalse_documentsAreNotInMeili() throws Exception {
        Path f = writeFile("notpushed.c", "int lynx_skip_marker(void) { return 3; }\n");
        run("index_file", f.toString(), "--source", SOURCE, "--push", "false");

        assertEquals(0, docCountForPath(SOURCE + "/notpushed.c"),
            "--push false must not push anything to Meili");
        assertFalse(chunks.listByPath(SOURCE + "/notpushed.c").isEmpty(),
            "--push false must still write SQLite chunks");
    }

    @Test
    void indexFile_pushFalseThenReindex_documentsAppear() throws Exception {
        Path f = writeFile("later.c", "int lynx_later_marker(void) { return 4; }\n");
        run("index_file", f.toString(), "--source", SOURCE, "--push", "false");
        run("reindex", "--source", SOURCE);

        List<MeiliClient.SearchHit> hits = meili.search(indexName, "lynx_later_marker",
            "source = \"" + SOURCE + "\"", 10);
        assertFalse(hits.isEmpty(), "reindex should sync what --push false left behind");
    }

    // -------------------------------------------------------------------------
    // Re-index: no stale documents
    // -------------------------------------------------------------------------

    @Test
    void reIndex_smallerFile_leavesNoStaleDocuments() throws Exception {
        Path f = writeFile("shrinking.c", pad("int lynx_shrink_marker(void) { return 5; }\n", 6000));
        run("index_file", f.toString(), "--source", SOURCE);
        String nodePath = SOURCE + "/shrinking.c";
        int bigDocs = docCountForPath(nodePath);
        assertTrue(bigDocs >= 2, "Fixture should produce several chunks, got " + bigDocs);

        Files.writeString(f, "int lynx_shrink_marker(void) { return 5; }\n");
        run("index_file", f.toString(), "--source", SOURCE);

        assertEquals(chunks.listByPath(nodePath).size(), docCountForPath(nodePath),
            "Meili doc count must match SQLite chunk count after re-index — no stale docs");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Number of Meili documents currently stored for one node path. */
    private int docCountForPath(String nodePath) throws Exception {
        return meili.search(indexName, "", "path = \"" + nodePath + "\"", 100).size();
    }

    private Path writeFile(String name, String content) throws Exception {
        Path f = tempDir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    /** Repeats filler after {@code head} until the text is at least {@code minBytes} long. */
    private static String pad(String head, int minBytes) {
        StringBuilder sb = new StringBuilder(head);
        String filler = "// filler line to force the chunker to emit several chunks.\n";
        while (sb.length() < minBytes) sb.append(filler);
        return sb.toString();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static String resolveTestKey(LynxIndexConfiguration cfg) {
        String envName = cfg.meili_master_key_env_name;
        if (envName != null && !envName.isBlank() && !"None".equalsIgnoreCase(envName)) {
            String envKey = System.getenv(envName);
            if (envKey != null && !envKey.isBlank()) return envKey;
        }
        return "aSampleMasterKey123456";
    }
}
