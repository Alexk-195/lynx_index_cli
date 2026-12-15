// @file_purpose Integration test: refresh must delete stale Meili docs on content-update (ticket 1300)
// @keywords refresh Meili orphan-docs stale content-update chunk-deletion deleteDocumentsByFilter
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies that refresh deletes stale Meilisearch docs for content-updated paths so that
 * old chunk ids (now orphaned after re-chunking) do not accumulate. Gated on a live
 * Meilisearch at localhost:7700; skips cleanly offline.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class RefreshMeiliOrphanTest {

    private static final String SOURCE = "orphan_integ_" + System.currentTimeMillis();

    @TempDir
    Path tempDir;

    private Path fixtureDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private MeiliClient meili;
    private String indexName;
    private Chunks chunks;

    @BeforeEach
    void setUp() throws Exception {
        fixtureDir = tempDir.resolve("fixture");
        Files.createDirectory(fixtureDir);

        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        chunks = new Chunks(Database.getConnection());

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
            "Meilisearch not available at localhost:7700 — skipping RefreshMeiliOrphanTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping RefreshMeiliOrphanTest");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long task = meili.deleteDocumentsByFilter(indexName,
                    "source = \"" + SOURCE + "\"");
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
        Path f = fixtureDir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    /** ~3 KB of distinctive code lines → produces multiple chunks. */
    private static String largeContent() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            sb.append(String.format("// line %03d: some source code for testing chunk orphan detection\n", i));
        }
        return sb.toString();
    }

    /** ~1.2 KB — fits in a single chunk, fewer than largeContent(). */
    private static String smallContent() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            sb.append(String.format("// small %03d: reduced version of the file\n", i));
        }
        return sb.toString();
    }

    /** Count Meili docs for a specific node path using a path filter browse. */
    private int countMeiliDocsForPath(String nodePath) throws Exception {
        String filter = "path = \"" + nodePath.replace("\"", "\\\"") + "\"";
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "", filter, 100);
        return hits.size();
    }

    // -------------------------------------------------------------------------
    // Core: content-updated path must not leave orphan docs
    // -------------------------------------------------------------------------

    /**
     * Index a multi-chunk file, then edit it to produce fewer chunks, then refresh.
     * Meili must contain exactly the current chunk count — no stale orphan docs.
     */
    @Test
    void contentUpdate_noOrphanDocs() throws Exception {
        String nodePath = SOURCE + "/code.c";
        Path f = writeFile("code.c", largeContent());
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));

        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        List<Chunks.Entry> firstChunks = chunks.listByPath(nodePath);
        assertTrue(firstChunks.size() >= 2, "Need multi-chunk file; got " + firstChunks.size());
        assertEquals(firstChunks.size(), countMeiliDocsForPath(nodePath),
            "Meili must have exactly the chunk count after first index");

        // Edit to fewer chunks and bump mtime
        Files.writeString(f, smallContent());
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("updated=1"), "Must report updated=1. Got: " + out);

        List<Chunks.Entry> secondChunks = chunks.listByPath(nodePath);
        assertTrue(secondChunks.size() < firstChunks.size(),
            "Smaller file should have fewer chunks; before=" + firstChunks.size()
                + " after=" + secondChunks.size());

        int meiliCount = countMeiliDocsForPath(nodePath);
        assertEquals(secondChunks.size(), meiliCount,
            "Meili must have exactly the new chunk count with zero orphan docs from the first index; "
                + "SQLite=" + secondChunks.size() + " Meili=" + meiliCount);
    }

    /**
     * Repeated edits must keep the Meili doc count stable (matching SQLite), never growing.
     */
    @Test
    void repeatedEdits_docCountStable() throws Exception {
        String nodePath = SOURCE + "/edit.c";
        Path f = writeFile("edit.c", largeContent());
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        for (int round = 0; round < 3; round++) {
            String content = (round % 2 == 0) ? smallContent() : largeContent();
            Files.writeString(f, content);
            Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L + round));
            run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

            List<Chunks.Entry> sqlChunks = chunks.listByPath(nodePath);
            int meiliCount = countMeiliDocsForPath(nodePath);
            assertEquals(sqlChunks.size(), meiliCount,
                "Round " + round + ": Meili doc count must equal SQLite chunk count; "
                    + "SQLite=" + sqlChunks.size() + " Meili=" + meiliCount);
        }
    }

    // -------------------------------------------------------------------------
    // Negative: new file and metadata-only must not trigger a delete
    // -------------------------------------------------------------------------

    /**
     * A newly added path has no prior Meili docs to delete — the command must not
     * attempt a delete (no error) and the docs must be pushed correctly.
     */
    @Test
    void newFile_noPriorDelete_docsPresent() throws Exception {
        String nodePath = SOURCE + "/new.c";
        writeFile("new.c", largeContent());

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("added=1"), "Must report added=1. Got: " + out);

        List<Chunks.Entry> sqlChunks = chunks.listByPath(nodePath);
        assertFalse(sqlChunks.isEmpty(), "Must have chunks for new file");
        assertEquals(sqlChunks.size(), countMeiliDocsForPath(nodePath),
            "New file: Meili must have exactly the chunk count");
    }

    /**
     * Metadata-only change (mtime moved, content bytes identical) must not delete or
     * re-push any Meili docs — doc count must be unchanged.
     */
    @Test
    void metadataOnly_meiliDocCountUnchanged() throws Exception {
        String nodePath = SOURCE + "/touch.c";
        Path f = writeFile("touch.c", largeContent());
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        int beforeCount = countMeiliDocsForPath(nodePath);
        assertTrue(beforeCount > 0, "Must have docs after first index");

        // Bump mtime only — content unchanged
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("meta_only=1"), "Must report meta_only=1. Got: " + out);

        assertEquals(beforeCount, countMeiliDocsForPath(nodePath),
            "Metadata-only refresh must not change Meili doc count");
    }
}
