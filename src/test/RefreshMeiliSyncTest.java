// @file_purpose Integration test: refresh repairs Meilisearch drift by itself and pushes full documents
// @keywords refresh chunks deleteDocumentsByFilter waitForTask drift meilisearch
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
 * Covers the two properties that used to force a manual {@code reindex} after a {@code refresh}:
 * a source whose Meilisearch documents went missing is rebuilt by the next refresh, and the
 * documents refresh writes carry the same fields as the ones reindex writes.
 * Gated on a live Meilisearch at localhost:7700; skips cleanly offline.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class RefreshMeiliSyncTest {

    private static final String SOURCE = "sync_integ_" + System.currentTimeMillis();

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
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);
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
            "Meilisearch not available at localhost:7700 — skipping RefreshMeiliSyncTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping RefreshMeiliSyncTest");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long task = meili.deleteDocumentsByFilter(indexName, "source = \"" + SOURCE + "\"");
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

    private static String content(String tag, int lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            sb.append(String.format("// %s %03d: source line for meili sync testing\n", tag, i));
        }
        return sb.toString();
    }

    private long meiliDocsForSource() throws Exception {
        return meili.countDocumentsForSource(indexName, SOURCE);
    }

    // -------------------------------------------------------------------------
    // Self-healing: drift is detected and repaired without a manual reindex
    // -------------------------------------------------------------------------

    /**
     * The failure the user hits in practice: Meilisearch loses the documents (it was down during
     * an earlier run, wiped, or restored from an older snapshot) while SQLite stays current.
     * Because nothing on disk changed, the mtime pre-filter skips every file — so refresh must
     * notice the count mismatch itself and rebuild the source.
     */
    @Test
    void meiliDocsMissing_refreshResyncsWithoutFileChanges() throws Exception {
        writeFile("a.c", content("alpha", 40));
        writeFile("b.c", content("beta", 40));
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        long expected = chunks.countBySource(SOURCE);
        assertTrue(expected > 0, "Precondition: source has chunks");
        assertEquals(expected, meiliDocsForSource(), "Precondition: first refresh synced Meili");

        // Wipe the source out of Meilisearch behind the command's back.
        meili.waitForTask(meili.deleteDocumentsByFilter(indexName,
            "source = \"" + SOURCE + "\""), 15_000);
        assertEquals(0, meiliDocsForSource(), "Precondition: docs are gone");

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("unchanged=2"),
            "Nothing changed on disk, so the walk must find no work. Got: " + out);
        assertTrue(out.contains("out of sync"),
            "Refresh must report the drift it repaired. Got: " + out);
        assertEquals(expected, meiliDocsForSource(),
            "Refresh must rebuild the source in Meilisearch with no separate reindex run");
    }

    /** A source that is already in sync must not be resynced (no drift reported, no churn). */
    @Test
    void inSyncSource_noResyncReported() throws Exception {
        writeFile("stable.c", content("stable", 40));
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertFalse(out.contains("out of sync"),
            "An in-sync source must not trigger a resync. Got: " + out);
        assertEquals(chunks.countBySource(SOURCE), meiliDocsForSource());
    }

    /** Deleting a file on disk must leave SQLite and Meilisearch agreeing on the count. */
    @Test
    void fileDeleted_countsStayInSync() throws Exception {
        writeFile("keep.c", content("keep", 40));
        Path gone = writeFile("gone.c", content("gone", 40));
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        Files.delete(gone);
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("removed=1"), "Must report removed=1. Got: " + out);
        assertFalse(out.contains("out of sync"),
            "The incremental delete must be enough — no resync needed. Got: " + out);
        assertEquals(chunks.countBySource(SOURCE), meiliDocsForSource());
    }

    // -------------------------------------------------------------------------
    // Chunk ids survive an edit, so documents are overwritten instead of replaced
    // -------------------------------------------------------------------------

    @Test
    void contentUpdate_keepsChunkIds() throws Exception {
        String nodePath = SOURCE + "/edit.c";
        Path f = writeFile("edit.c", content("first", 60));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        List<Long> before = chunks.listByPath(nodePath).stream().map(Chunks.Entry::id).toList();

        Files.writeString(f, content("second", 60));
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("updated=1"), "Must report updated=1. Got: " + out);

        List<Long> after = chunks.listByPath(nodePath).stream().map(Chunks.Entry::id).toList();
        assertEquals(before, after,
            "Re-chunking a same-sized file must reuse its chunk row ids");
        assertEquals(chunks.countBySource(SOURCE), meiliDocsForSource());

        // The re-pushed document must carry the new content, not the old one.
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "second",
            "path = \"" + nodePath + "\"", 20);
        assertFalse(hits.isEmpty(), "Updated content must be searchable after refresh");
    }

    // -------------------------------------------------------------------------
    // Progress reporting
    // -------------------------------------------------------------------------

    private static String lastLine(String out) {
        String[] lines = out.strip().split("\n");
        return lines[lines.length - 1].strip();
    }

    /**
     * "Refresh complete" must be the last thing a run prints. The summary used to be printed
     * before the Meilisearch sync, so the command carried on working — sometimes for a long
     * time — after telling the user it was done.
     */
    @Test
    void summaryIsPrintedLast_afterTheMeiliSync() throws Exception {
        writeFile("first.c", content("first", 40));
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(lastLine(out).startsWith("Refresh complete"),
            "Summary must be the final line of a first index. Got: " + out);

        // ...including the run that repairs drift, which does the most work after the walk.
        meili.waitForTask(meili.deleteDocumentsByFilter(indexName,
            "source = \"" + SOURCE + "\""), 15_000);
        out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("out of sync"), "Precondition: this run resynced. Got: " + out);
        assertTrue(lastLine(out).startsWith("Refresh complete"),
            "Summary must be the final line even when the run resyncs. Got: " + out);
        assertTrue(lastLine(out).contains("[Meilisearch resynced]"),
            "Summary must say the source was resynced. Got: " + out);
    }

    /** The stage lines say which phase is running; a small refresh must not log per file. */
    @Test
    void stageLinesArePrinted_withoutPerFileNoise() throws Exception {
        for (int i = 0; i < 12; i++) writeFile("stage" + i + ".c", content("stage" + i, 30));
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        assertTrue(out.contains("Scanning "), "Must announce the scan. Got: " + out);
        assertTrue(out.contains("Reconciling 12 file(s)"), "Must announce reconcile. Got: " + out);
        assertTrue(out.contains("Syncing Meilisearch"), "Must announce the Meili sync. Got: " + out);
        assertTrue(out.contains("waiting for Meilisearch to confirm"),
            "Must say it is waiting on the queue. Got: " + out);
        assertTrue(out.strip().split("\n").length < 12,
            "A 12-file refresh must not print a line per file. Got: " + out);
    }

    /**
     * A queue that drains at once must not add a "confirmed N/N" line — progress lines are for
     * runs where there is actually something to watch.
     */
    @Test
    void quickSync_printsNoConfirmationProgress() throws Exception {
        writeFile("quick.c", content("quick", 30));
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        assertFalse(out.contains("confirmed "),
            "A single-task sync needs no confirmation progress. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Task volume: a batch of changed files must not mean a task per file
    // -------------------------------------------------------------------------

    /** Newest Meilisearch task uid, read straight from the REST API. */
    private long latestTaskUid() throws Exception {
        java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();
        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder()
            .uri(java.net.URI.create(cli.getConfig().meili_host + "/tasks?limit=1"))
            .GET().build();
        String body = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofString()).body();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"uid\":(\\d+)").matcher(body);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    /**
     * Refresh used to enqueue one delete task per content-updated file and block on each one
     * before pushing. Ten edited files must cost a handful of tasks, not one per file.
     */
    @Test
    void manyChangedFiles_enqueueFewTasks() throws Exception {
        for (int i = 0; i < 10; i++) {
            Path f = writeFile("batch" + i + ".c", content("batch" + i, 40));
            Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        }
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        for (int i = 0; i < 10; i++) {
            Path f = fixtureDir.resolve("batch" + i + ".c");
            Files.writeString(f, content("batch" + i + "_edited", 44));
            Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L + i));
        }

        long before = latestTaskUid();
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("updated=10"), "Must report updated=10. Got: " + out);
        long enqueued = latestTaskUid() - before;

        assertTrue(enqueued <= 3,
            "Ten changed files must be synced with a couple of batched tasks, not one per file;"
                + " tasks enqueued=" + enqueued);
        assertEquals(chunks.countBySource(SOURCE), meiliDocsForSource());
    }

    // -------------------------------------------------------------------------
    // Documents written by refresh carry the same fields as reindex writes
    // -------------------------------------------------------------------------

    /**
     * A file ingested with an explicit --version keeps that version in Meilisearch after a
     * later refresh re-chunks it. Refresh used to build a reduced document that dropped
     * version/version_num, so version-filtered searches silently lost the file until reindex.
     */
    @Test
    void refreshedDocs_keepVersionFilterable() throws Exception {
        Path f = writeFile("versioned.c", content("versioned", 40));
        run("index_file", f.toString(), "--source", SOURCE, "--version", "18.2.0", "--push");

        // Edit the file so refresh re-chunks and re-pushes it.
        Files.writeString(f, content("versioned_edited", 45));
        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(out.contains("updated=1"), "Must report updated=1. Got: " + out);

        String filter = "version_num = " + VersionEncoder.encode("18.2.0");
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "", filter, 20);
        assertFalse(hits.isEmpty(),
            "Documents pushed by refresh must still be filterable by version_num");
    }
}
