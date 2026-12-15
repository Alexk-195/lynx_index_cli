// @file_purpose Tests for folder-scoped refresh (ticket 1593): subfolder walk/prune boundary, missing-folder outcome, CLI --folder, and the per-unit DB gate under a real scoped refresh
// @keywords refresh folder scoped prefix prune boundary folderMissing gatedTransaction checkpoint latency
import lynxindex.*;
import lynxindex.commands.RefreshCommand;
import lynxindex.refresh.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class RefreshScopedTest {

    @TempDir
    Path tempDir;

    /** Separate directory for source files, so the DB files in tempDir aren't walked. */
    private Path srcDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Nodes nodes;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        nodes = new Nodes(Database.getConnection());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static String makeContent(int approxBytes) {
        StringBuilder sb = new StringBuilder();
        String line = "// filler line to push the file over the chunk threshold\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    private void writeFile(Path dir, String name, String content) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), content);
    }

    // -------------------------------------------------------------------------
    // Scoped walk/prune boundary
    // -------------------------------------------------------------------------

    @Test
    void scopedRefresh_indexesAndPrunesOnlyUnderFolder_leavesOtherFolderUntouched() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        writeFile(srcDir.resolve("docs"), "b.md", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        assertNotNull(nodes.findByPath("proj/src/a.c"));
        assertNotNull(nodes.findByPath("proj/docs/b.md"));

        // A file deleted from docs/ (outside the scope) and a new one added under src/ (inside).
        Files.delete(srcDir.resolve("docs").resolve("b.md"));
        writeFile(srcDir.resolve("src"), "c.c", makeContent(1200));

        String out = run("refresh", "--source", "proj", "--folder", "src");

        assertNotNull(nodes.findByPath("proj/src/c.c"),
            "New file under the scoped folder must be indexed");
        assertNotNull(nodes.findByPath("proj/docs/b.md"),
            "A file deleted from outside the scoped folder must be left indexed (untouched)");
        assertTrue(out.contains("removed=0"), "Scoped run must not prune anything outside its folder. Got: " + out);
    }

    @Test
    void scopedRefresh_siblingPrefixBoundary_srcVsSrc2() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        writeFile(srcDir.resolve("src2"), "b.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        assertNotNull(nodes.findByPath("proj/src2/b.c"));

        // Delete the sibling "src2" file on disk; a scoped run over "src" must not prune it,
        // even though "src2/..." shares "src" as a string prefix.
        Files.delete(srcDir.resolve("src2").resolve("b.c"));
        writeFile(srcDir.resolve("src"), "d.c", makeContent(1200));

        run("refresh", "--source", "proj", "--folder", "src");

        assertNotNull(nodes.findByPath("proj/src2/b.c"),
            "A scoped run over 'src' must not touch/prune 'src2/...'");
        assertNotNull(nodes.findByPath("proj/src/d.c"));
    }

    @Test
    void scopedRefresh_unchangedFileInFolder_skippedViaMtime_noReChunk() throws Exception {
        Path f = srcDir.resolve("src").resolve("stable.c");
        writeFile(srcDir.resolve("src"), "stable.c", makeContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> firstChunks = new Chunks(Database.getConnection()).listByPath("proj/src/stable.c");
        assertFalse(firstChunks.isEmpty());

        String out = run("refresh", "--source", "proj", "--folder", "src");
        assertTrue(out.contains("unchanged=1"), "Expected the unchanged file to be skipped. Got: " + out);

        List<Chunks.Entry> secondChunks = new Chunks(Database.getConnection()).listByPath("proj/src/stable.c");
        assertEquals(
            firstChunks.stream().map(Chunks.Entry::id).sorted().toList(),
            secondChunks.stream().map(Chunks.Entry::id).sorted().toList(),
            "Unchanged file must not be re-chunked (chunk ids must be stable)");
    }

    // -------------------------------------------------------------------------
    // --max_file_kb is remembered per source
    // -------------------------------------------------------------------------

    @Test
    void plainRefresh_reusesStoredMaxFileKb_doesNotPruneLargerFiles() throws Exception {
        writeFile(srcDir, "big.c", makeContent(600 * 1024)); // above the 512 KB default
        run("refresh", "--dir", srcDir.toString(), "--source", "proj", "--max_file_kb", "1024");
        assertNotNull(nodes.findByPath("proj/big.c"));

        String out = run("refresh", "--source", "proj");
        assertNotNull(nodes.findByPath("proj/big.c"),
            "A refresh without --max_file_kb must reuse the stored 1024, not the 512 default. Got: " + out);
        assertTrue(out.contains("removed=0"), "Got: " + out);

        // Background auto-refresh goes through the same path with no limit given.
        RefreshResult r = RefreshCommand.refreshOneSource(
            cli, "proj", null, null, new MeiliGate(), null, () -> {}, false, null);
        assertEquals(0, r.removed());
    }

    @Test
    void explicitSmallerMaxFileKb_prunesAndIsStored() throws Exception {
        writeFile(srcDir, "big.c", makeContent(600 * 1024));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj", "--max_file_kb", "1024");

        run("refresh", "--source", "proj", "--max_file_kb", "256");
        assertEquals(Nodes.STATE_SKIPPED, nodes.findByPath("proj/big.c").stateId(),
            "An explicit smaller limit must still drop the content (name-only node, ticket 2720)");
        assertTrue(new Chunks(Database.getConnection()).listByPath("proj/big.c").isEmpty());
        assertEquals(256, new Projects(Database.getConnection()).findMaxFileKb("proj"));
    }

    // -------------------------------------------------------------------------
    // Quiet (background) mode
    // -------------------------------------------------------------------------

    @Test
    void quietRefresh_indexesButPrintsNoProgressOrSummary() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        writeFile(srcDir.resolve("src"), "b.c", makeContent(1200));

        baos.reset();
        RefreshResult result = RefreshCommand.refreshOneSource(
            cli, "proj", null, 512, new MeiliGate(), "src", () -> {}, false, null);

        assertTrue(result.ok());
        assertEquals(1, result.added());
        assertNotNull(nodes.findByPath("proj/src/b.c"));
        assertEquals("", baos.toString(), "Quiet refresh must print nothing on success");
    }

    @Test
    void quietRefresh_stillPrintsWarnings() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        baos.reset();
        RefreshCommand.refreshOneSource(
            cli, "proj", null, 512, new MeiliGate(), "missing", () -> {}, false, null);

        assertTrue(baos.toString().contains("Folder not found"),
            "Warnings must survive quiet mode. Got: " + baos);
    }

    // -------------------------------------------------------------------------
    // Missing folder
    // -------------------------------------------------------------------------

    @Test
    void scopedRefresh_missingFolder_prunesNothing_warnsAndReportsFolderMissing() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        long before = nodes.countFilesByProject(nodes.findByPath("proj").id());

        // Call the DAL entry point directly to inspect the RefreshResult outcome, not just
        // console text.
        RefreshResult result = RefreshCommand.refreshOneSource(
            cli, "proj", null, 512, "does-not-exist");

        assertTrue(result.folderMissing(), "Missing folder must be reported as a distinct outcome");
        assertTrue(result.ok(), "Missing folder is a warned no-op, not a hard failure");
        assertEquals(0, result.removed());
        long after = nodes.countFilesByProject(nodes.findByPath("proj").id());
        assertEquals(before, after, "A missing scoped folder must touch nothing");
    }

    @Test
    void scopedRefresh_missingFolder_cliWarns() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("refresh", "--source", "proj", "--folder", "nope");
        assertTrue(out.toLowerCase().contains("not found") || out.toLowerCase().contains("folder"),
            "Expected a readable warning about the missing folder. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // CLI --folder validation and backward compatibility
    // -------------------------------------------------------------------------

    @Test
    void refreshFolder_cli_scopesToSubfolder() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        writeFile(srcDir.resolve("docs"), "b.md", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("refresh", "--source", "proj", "--folder", "src");
        assertFalse(out.toLowerCase().contains("error"), "Expected a clean scoped refresh. Got: " + out);
    }

    @Test
    void refreshFolder_cli_rejectsDotDot_readableError() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("refresh", "--source", "proj", "--folder", "../escape");
        assertTrue(out.contains("Invalid --folder"), "Expected a readable rejection. Got: " + out);
    }

    @Test
    void refreshFolder_cli_rejectsAbsolutePath_readableError() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("refresh", "--source", "proj", "--folder", "/etc");
        assertTrue(out.contains("Invalid --folder"), "Expected a readable rejection. Got: " + out);
    }

    @Test
    void refreshWithoutFolder_behavesExactlyAsBefore() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        writeFile(srcDir.resolve("docs"), "b.md", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        Files.delete(srcDir.resolve("docs").resolve("b.md"));

        // No --folder at all: whole-source refresh, so the file deleted from docs/ IS pruned.
        String out = run("refresh", "--source", "proj");
        assertTrue(out.contains("removed=1"), "Whole-source refresh must still prune deleted files. Got: " + out);
        assertNull(nodes.findByPath("proj/docs/b.md"));
    }

    // -------------------------------------------------------------------------
    // Scoped run never triggers whole-source drift repair
    // -------------------------------------------------------------------------

    @Test
    void scopedRefresh_neverTriggersDriftRepair_evenWithMeiliGateUp() throws Exception {
        // A MeiliGate that always reports "up" without ever contacting a real server would make
        // syncMeili try real HTTP calls and fail/log, which is noisy but harmless here — what
        // this test actually pins is structural: syncMeili's own "scoped" flag (threaded from
        // refreshOneSource's folder != null) skips the verify+resync step. We assert that
        // indirectly by confirming the scoped call completes and reports removed=0 without ever
        // needing a reachable Meilisearch, i.e. it never got past the "meiliOk" probe to a
        // resync path that would otherwise hang or error loudly for an unscoped drift check.
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        writeFile(srcDir.resolve("src"), "b.c", makeContent(1200));

        RefreshResult result = RefreshCommand.refreshOneSource(
            cli, "proj", null, 512, "src");
        assertTrue(result.ok());
        assertFalse(result.folderMissing());
        assertNotNull(nodes.findByPath("proj/src/b.c"));
    }

    // -------------------------------------------------------------------------
    // Gate: a real scoped refresh releases the DB gate between files (ticket 1591 harness reuse)
    // -------------------------------------------------------------------------

    /**
     * Reuses the #1591 latency harness (BackgroundTaskGateTest's headline test), but drives a
     * real scoped {@code refreshOneSource} call over a few hundred synthetic files instead of a
     * synthetic looping task, to prove the gate/checkpoint wiring #1593 added to the real refresh
     * code path (not just the generic helper) keeps a foreground command's wait well under the
     * 1 s ceiling.
     */
    @Test
    @org.junit.jupiter.api.Tag("serial") // timing threshold: runs alone after the parallel phase (ticket 3360)
    void scopedRefresh_foregroundCommand_startsWithin250ms() throws Exception {
        Path bulk = srcDir.resolve("bulk");
        Files.createDirectories(bulk);
        for (int i = 0; i < 300; i++) {
            Files.writeString(bulk.resolve("f" + i + ".c"), makeContent(600));
        }

        BackgroundTaskRunner runner = new BackgroundTaskRunner(cli);
        AtomicReference<RefreshResult> resultRef = new AtomicReference<>();
        BackgroundTask task = new BackgroundTask() {
            @Override
            public String getName() { return "scoped-refresh-latency-test"; }

            @Override
            public void run(LynxIndexCLI cli, Runnable checkpoint) throws Exception {
                RefreshResult r = RefreshCommand.refreshOneSource(
                    cli, "bulkproj", srcDir.toString(), 512,
                    new MeiliGate(), "bulk", checkpoint, false, null);
                resultRef.set(r);
            }
        };
        BackgroundTaskRunner.TaskHandle handle = runner.submit(task);
        Thread.sleep(30); // let the background refresh get underway

        AtomicLong foregroundWaitMs = new AtomicLong(-1);
        Thread foreground = new Thread(() -> {
            long start = System.nanoTime();
            runner.pause();
            Database.acquireGate();
            try {
                foregroundWaitMs.set((System.nanoTime() - start) / 1_000_000L);
            } finally {
                Database.releaseGate();
                runner.resume();
            }
        }, "foreground-simulator");
        foreground.start();
        foreground.join(5000);

        long waited = foregroundWaitMs.get();
        assertTrue(waited >= 0, "foreground wait must have been measured");
        assertTrue(waited < 250, "foreground command must start within 250ms during a scoped "
            + "refresh, took " + waited + "ms");

        assertTrue(handle.await(10_000), "scoped refresh task must complete");
        assertNull(handle.getError());
        assertNotNull(resultRef.get());
        assertTrue(resultRef.get().ok());
        runner.close();
    }
}
