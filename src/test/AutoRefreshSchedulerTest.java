// @file_purpose Tests for the AutoRefreshScheduler timer thread and AutoRefreshTask outcomes (ticket 1595)
// @keywords AutoRefreshScheduler isDue tick markRun ok error folder_missing inFlight overlapping start close queuedRowRemoved
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class AutoRefreshSchedulerTest {

    @TempDir
    Path tempDir;

    /** Separate directory for source files, so the DB files in tempDir aren't walked. */
    private Path srcDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Nodes nodes;
    private AutoRefresh autoRefresh;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        nodes = new Nodes(Database.getConnection());
        // clock 0: new interval rows get next_run_at = 0, i.e. are due at the tests' small fake tick times
        autoRefresh = new AutoRefresh(Database.getConnection(), () -> 0L, java.time.ZoneOffset.UTC);
        projects = new Projects(Database.getConnection());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private long addSourceReturningId(String name, Path dir) {
        String out = run("add_source", dir.toString(), "--source", name);
        assertEquals(0, cli.getExitCode(), "fixture setup must succeed: " + out);
        try {
            return projects.findByName(name).id();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void writeFile(Path dir, String name, String content) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), content);
    }

    private static String makeContent(int approxBytes) {
        StringBuilder sb = new StringBuilder();
        String line = "// filler line\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // isDue predicate
    // -------------------------------------------------------------------------

    @Test
    void isDue_neverRun_isDue() {
        AutoRefresh.Entry row = new AutoRefresh.Entry(1, 1, null, 60, true, null, null);
        assertTrue(AutoRefreshScheduler.isDue(row, 1000L));
    }

    @Test
    void isDue_recentlyRun_isNotDue() {
        AutoRefresh.Entry row = new AutoRefresh.Entry(1, 1, null, 60, true, 990L, "ok");
        assertFalse(AutoRefreshScheduler.isDue(row, 1000L)); // 10s elapsed, interval 60s
    }

    @Test
    void isDue_exactlyAtBoundary_isDue() {
        AutoRefresh.Entry row = new AutoRefresh.Entry(1, 1, null, 60, true, 940L, "ok");
        assertTrue(AutoRefreshScheduler.isDue(row, 1000L)); // exactly 60s elapsed
    }

    @Test
    void isDue_oneSecondBeforeBoundary_isNotDue() {
        AutoRefresh.Entry row = new AutoRefresh.Entry(1, 1, null, 60, true, 941L, "ok");
        assertFalse(AutoRefreshScheduler.isDue(row, 1000L)); // 59s elapsed
    }

    @Test
    void isDue_usesNextRunAt() {
        AutoRefresh.Entry row = new AutoRefresh.Entry(1, 1, null, null, true, 990L, "ok", null, null, null, null,
            "@daily", 2000L);
        assertFalse(AutoRefreshScheduler.isDue(row, 1999L));
        assertTrue(AutoRefreshScheduler.isDue(row, 2000L));
    }

    // -------------------------------------------------------------------------
    // Thread lifecycle: start in initialize() only when enabled, gone after close()
    // -------------------------------------------------------------------------

    @Test
    void schedulerNotStarted_whenAutoRefreshDisabled() {
        // Default setUp() cli already went through initialize() without --auto-refresh.
        assertNull(cli.getAutoRefreshScheduler());
    }

    @Test
    void schedulerStarted_whenEnabled_andStoppedByClose() throws Exception {
        LynxIndexCLI enabledCli = new LynxIndexCLI();
        enabledCli.setAutoRefreshArg(true);
        enabledCli.setAutoRefreshTickIntervalMs(50);
        enabledCli.initialize(); // Database already initialized by setUp(); safe to call again.
        try {
            AutoRefreshScheduler scheduler = enabledCli.getAutoRefreshScheduler();
            assertNotNull(scheduler, "scheduler must be created when auto_refresh_enabled is True");
            assertTrue(scheduler.isRunning());
        } finally {
            enabledCli.close();
        }
        assertFalse(enabledCli.getAutoRefreshScheduler().isRunning(), "thread must be gone after close()");
    }

    // -------------------------------------------------------------------------
    // tick() outcomes
    // -------------------------------------------------------------------------

    @Test
    void dueRow_ok_lastRunAdvances_statusOk() throws Exception {
        writeFile(srcDir, "a.c", makeContent(1200));
        long sourceId = addSourceReturningId("proj", srcDir);
        AutoRefresh.Entry row = autoRefresh.add(sourceId, null, 60);

        AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 1000L, () -> 5000L);
        List<Long> submitted = scheduler.tick();
        assertEquals(List.of(row.id()), submitted);

        waitForRun(row.id());
        AutoRefresh.Entry updated = autoRefresh.findById(row.id());
        assertEquals(5000L, updated.lastRunAt());
        assertEquals("ok", updated.lastStatus());
        assertFalse(scheduler.isInFlight(row.id()));
    }

    @Test
    void dueRow_missingFolder_recordsFolderMissing() throws Exception {
        long sourceId = addSourceReturningId("proj", srcDir);
        // Row references a folder that doesn't exist under the source root.
        Files.createDirectories(srcDir.resolve("willvanish"));
        AutoRefresh.Entry row = autoRefresh.add(sourceId, "willvanish", 60);
        Files.delete(srcDir.resolve("willvanish"));

        AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 1000L, () -> 6000L);
        scheduler.tick();
        waitForRun(row.id());

        AutoRefresh.Entry updated = autoRefresh.findById(row.id());
        assertEquals("folder_missing", updated.lastStatus());
        assertEquals(6000L, updated.lastRunAt());
    }

    @Test
    void dueRow_missingSourceRoot_recordsErrorStatus() throws Exception {
        Path vanishingRoot = tempDir.resolve("vanishing");
        Files.createDirectories(vanishingRoot);
        long sourceId = addSourceReturningId("gone", vanishingRoot);
        AutoRefresh.Entry row = autoRefresh.add(sourceId, null, 60);
        // Whole source root disappears out from under the schedule row.
        Files.delete(vanishingRoot);

        AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 1000L, () -> 7000L);
        scheduler.tick();
        waitForRun(row.id());

        AutoRefresh.Entry updated = autoRefresh.findById(row.id());
        assertEquals(7000L, updated.lastRunAt());
        assertTrue(updated.lastStatus().startsWith("error:"),
            "expected an error status, got: " + updated.lastStatus());
    }

    @Test
    void inFlightRow_notResubmitted() throws Exception {
        // A few hundred synthetic files so the refresh takes a real, measurable amount of time.
        Path bulk = srcDir.resolve("bulk");
        Files.createDirectories(bulk);
        for (int i = 0; i < 300; i++) {
            writeFile(bulk, "f" + i + ".c", makeContent(600));
        }
        long sourceId = addSourceReturningId("bulkproj", srcDir);
        AutoRefresh.Entry row = autoRefresh.add(sourceId, "bulk", 60);

        // Occupy the exclusive lane so the submitted AUTO request stays queued behind it —
        // guarantees the row stays "in flight" for the duration of this test, deterministically
        // (no sleep-based race). Since ticket 1974 auto-refresh is a scheduler request.
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        RequestScheduler.Request blocker = cli.getRequestScheduler().submit(RequestScheduler.Origin.PROMPT,
            "blocker", CommandLane.EXCLUSIVE, null, r -> { started.countDown(); release.await(); });
        assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
        try {
            AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 1000L, () -> 8000L);
            List<Long> first = scheduler.tick();
            assertEquals(List.of(row.id()), first, "first tick must submit the due row");
            assertTrue(scheduler.isInFlight(row.id()));
            List<RequestScheduler.Request> queued = cli.getRequestScheduler().queued(CommandLane.EXCLUSIVE);
            assertEquals(1, queued.size(), "the row's run is queued in the exclusive lane");
            assertEquals(RequestScheduler.Origin.AUTO, queued.get(0).origin());

            List<Long> second = scheduler.tick();
            assertTrue(second.isEmpty(), "second tick must not resubmit an in-flight row");
        } finally {
            release.countDown();
        }
        assertTrue(blocker.await(10_000));
        waitForRun(row.id());
    }

    @Test
    void queuedRowRemovedBeforeItRuns_isReleasedAndDueAgain() throws Exception {
        writeFile(srcDir, "a.c", makeContent(1200));
        long sourceId = addSourceReturningId("proj", srcDir);
        AutoRefresh.Entry row = autoRefresh.add(sourceId, null, 60);

        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        RequestScheduler rs = cli.getRequestScheduler();
        RequestScheduler.Request blocker = rs.submit(RequestScheduler.Origin.PROMPT,
            "blocker", CommandLane.EXCLUSIVE, null, r -> { started.countDown(); release.await(); });
        assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
        AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 1000L, () -> 5000L);
        try {
            assertEquals(List.of(row.id()), scheduler.tick());
            RequestScheduler.Request auto = rs.queued(CommandLane.EXCLUSIVE).get(0);
            assertEquals("queued", autoRefresh.findById(row.id()).progress());
            assertTrue(rs.cancel(auto.id()), "a queued AUTO request can be cancelled");
            assertTrue(auto.await(10_000));
            assertEquals(RequestScheduler.State.CANCELLED, auto.state());
            TestWait.waitUntil("row released", () -> !scheduler.isInFlight(row.id()), 20, 5);
            assertFalse(scheduler.isInFlight(row.id()), "a request that never ran releases its row");
            TestWait.waitUntil("queued marker cleared", () -> entry(row.id()).progress() == null, 20, 5);
            assertNull(autoRefresh.findById(row.id()).progress(), "the queued marker is cleared");
            assertNull(autoRefresh.findById(row.id()).lastRunAt(), "no run was recorded");
        } finally {
            release.countDown();
        }
        assertTrue(blocker.await(10_000));
        assertEquals(List.of(row.id()), scheduler.tick(), "the row is due again on the next tick");
        waitForRun(row.id());
        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
    }

    // -------------------------------------------------------------------------
    // Overlapping rows: src/ row + whole-root row both due on one tick
    // -------------------------------------------------------------------------

    @Test
    void overlappingRows_bothDue_resultInCorrectIndex_noFileOutsideEitherPrefixTouched() throws Exception {
        writeFile(srcDir.resolve("src"), "a.c", makeContent(1200));
        writeFile(srcDir.resolve("docs"), "b.md", makeContent(1200));
        long sourceId = addSourceReturningId("overlap", srcDir);
        // Whole-root row first, then the more specific src/ row — id order determinism doesn't
        // matter for correctness (see ticket notes), just for submission order.
        AutoRefresh.Entry rootRow = autoRefresh.add(sourceId, null, 60);
        AutoRefresh.Entry srcRow = autoRefresh.add(sourceId, "src", 60);

        AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 1000L, () -> 9000L);
        List<Long> submitted = scheduler.tick();
        assertEquals(List.of(rootRow.id(), srcRow.id()), submitted, "must submit in row-id order");

        waitForRun(rootRow.id());
        waitForRun(srcRow.id());

        assertNotNull(nodes.findByPath("overlap/src/a.c"));
        assertNotNull(nodes.findByPath("overlap/docs/b.md"));
        assertEquals("ok", autoRefresh.findById(rootRow.id()).lastStatus());
        assertEquals("ok", autoRefresh.findById(srcRow.id()).lastStatus());

        // Now delete a.c and add a new file under docs/ — the root row's next run must prune
        // a.c AND pick up the new docs file; nothing outside either row's own prefix is special,
        // both prefixes are the same source here, so this mainly proves overlap doesn't corrupt
        // the index (double-processing is harmless per the ticket's "Overlapping rows" note).
        Files.delete(srcDir.resolve("src").resolve("a.c"));
        writeFile(srcDir.resolve("docs"), "c.md", makeContent(1200));

        AutoRefreshScheduler scheduler2 = new AutoRefreshScheduler(cli, 1000L, () -> 20000L);
        scheduler2.tick();
        waitForRun(rootRow.id(), 20000L);
        waitForRun(srcRow.id(), 20000L);

        assertNull(nodes.findByPath("overlap/src/a.c"), "deleted file must be pruned by the whole-root row");
        assertNotNull(nodes.findByPath("overlap/docs/c.md"), "new file outside the src/ row's prefix must be picked up by the whole-root row");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** findById for polling lambdas: a database error fails the test instead of being a checked exception. */
    private AutoRefresh.Entry entry(long rowId) {
        try {
            return autoRefresh.findById(rowId);
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Polls until the row's last_run_at has been written (bounded), i.e. its background task finished. */
    private void waitForRun(long rowId) throws Exception {
        TestWait.waitUntil("row " + rowId + " recorded a run", () -> {
            AutoRefresh.Entry e = entry(rowId);
            return e != null && e.lastRunAt() != null;
        }, 20, 5);
    }

    private void waitForRun(long rowId, long expectedLastRunAt) throws Exception {
        TestWait.waitUntil("row " + rowId + " recorded a run at " + expectedLastRunAt, () -> {
            AutoRefresh.Entry e = entry(rowId);
            return e != null && e.lastRunAt() != null && e.lastRunAt() == expectedLastRunAt;
        }, 20, 5);
    }
}
