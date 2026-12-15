// @file_purpose Tests for cron / next_run_at scheduling of AutoRefreshScheduler driven by an injectable clock (ticket 2272)
// @keywords AutoRefreshScheduler cron next_run_at slot nextRunAfterRun missed-slots collapse requestRun clockedDal clockedScheduler tickAndWait folder_missing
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
public class AutoRefreshSchedulerCronTest {

    @TempDir
    Path tempDir;

    private Path srcDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        projects = new Projects(Database.getConnection());

        baos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);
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
    // Cron / next_run_at scheduling (ticket 2272), driven by an injectable clock
    // -------------------------------------------------------------------------

    private static final java.time.ZoneId UTC = java.time.ZoneOffset.UTC;
    private static final long T0 = 1_700_000_000L;      // 2023-11-14T22:13:20Z
    private static final long SLOT = T0 + 2800L;        // 23:00:00Z, first slot of "0 * * * *"
    private final java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(T0);

    private AutoRefresh clockedDal() {
        return new AutoRefresh(Database.getConnection(), clock::get, UTC);
    }

    private AutoRefreshScheduler clockedScheduler() {
        return new AutoRefreshScheduler(cli, 1000L, clock::get, UTC);
    }

    /** Ticks; if the row was submitted, waits until its run is recorded. Returns the submitted ids. */
    private List<Long> tickAndWait(AutoRefreshScheduler scheduler, long rowId) throws Exception {
        List<Long> submitted = scheduler.tick();
        if (submitted.contains(rowId)) {
            TestWait.waitUntil("the run of row " + rowId + " is recorded", () -> {
                try { return !scheduler.isInFlight(rowId) && clockedDal().findById(rowId).lastRunAt() != null; }
                catch (Exception e) { return false; }
            }, 20, 5);
            assertFalse(scheduler.isInFlight(rowId));
        }
        return submitted;
    }

    private long fixtureSource() throws Exception {
        writeFile(srcDir, "a.c", makeContent(1200));
        return addSourceReturningId("proj", srcDir);
    }

    @Test
    void newCronRow_notDueUntilFirstSlot_newIntervalRow_dueOnFirstTick() throws Exception {
        long sourceId = fixtureSource();
        AutoRefresh.Entry cron = clockedDal().add(sourceId, null, null, "0 * * * *", null);
        AutoRefresh.Entry interval = clockedDal().add(sourceId, "", 600, null, null);
        assertEquals(SLOT, cron.nextRunAt());
        AutoRefreshScheduler scheduler = clockedScheduler();

        assertEquals(List.of(interval.id()), tickAndWait(scheduler, interval.id()), "only the interval row is due");
        clock.set(SLOT - 1);
        assertFalse(scheduler.tick().contains(cron.id()), "cron row waits for its slot");
        clock.set(SLOT);
        assertTrue(tickAndWait(scheduler, cron.id()).contains(cron.id()));
        assertEquals(SLOT + 3600, clockedDal().findById(cron.id()).nextRunAt());
    }

    @Test
    void afterRun_nextRunAdvancesFromSlot_noDrift() throws Exception {
        long sourceId = fixtureSource();
        AutoRefresh.Entry interval = clockedDal().add(sourceId, null, 600, null, null); // slot = T0
        AutoRefreshScheduler scheduler = clockedScheduler();
        clock.set(T0 + 45); // tick fires late and the run finishes late
        assertEquals(List.of(interval.id()), tickAndWait(scheduler, interval.id()));
        AutoRefresh.Entry after = clockedDal().findById(interval.id());
        assertEquals(T0 + 600, after.nextRunAt(), "slot + interval, not finish time + interval");
        assertEquals(T0 + 45, after.lastRunAt());
        assertEquals("ok", after.lastStatus());
    }

    @Test
    void missedSlots_collapseIntoOneRun_thenBackOnGrid() throws Exception {
        long sourceId = fixtureSource();
        AutoRefresh.Entry cron = clockedDal().add(sourceId, null, null, "0 * * * *", null);
        AutoRefreshScheduler scheduler = clockedScheduler();
        clock.set(SLOT + 3 * 3600 + 30); // three slots (23:00, 00:00, 01:00) plus 02:00 passed unnoticed
        assertEquals(List.of(cron.id()), tickAndWait(scheduler, cron.id()));
        assertEquals(SLOT + 4 * 3600, clockedDal().findById(cron.id()).nextRunAt());
        assertTrue(scheduler.tick().isEmpty(), "no burst of catch-up runs");
    }

    @Test
    void afterTrigger_cronRowReturnsToItsSlots() throws Exception {
        long sourceId = fixtureSource();
        AutoRefresh.Entry cron = clockedDal().add(sourceId, null, null, "0 * * * *", null);
        AutoRefreshScheduler scheduler = clockedScheduler();
        assertTrue(scheduler.tick().isEmpty());
        clockedDal().requestRun(cron.id(), T0 + 10);
        clock.set(T0 + 20);
        assertEquals(List.of(cron.id()), tickAndWait(scheduler, cron.id()));
        assertEquals(SLOT, clockedDal().findById(cron.id()).nextRunAt(), "back on the regular grid");
    }

    @Test
    void failedRun_missingFolder_advancesNextRunAtLikeSuccess() throws Exception {
        long sourceId = fixtureSource();
        java.nio.file.Files.createDirectory(srcDir.resolve("gone"));
        AutoRefresh.Entry row = clockedDal().add(sourceId, "gone", null, "0 * * * *", null);
        java.nio.file.Files.delete(srcDir.resolve("gone"));
        clock.set(SLOT);
        AutoRefreshScheduler scheduler = clockedScheduler();
        assertTrue(tickAndWait(scheduler, row.id()).contains(row.id()));
        AutoRefresh.Entry after = clockedDal().findById(row.id());
        assertEquals("folder_missing", after.lastStatus());
        assertEquals(SLOT + 3600, after.nextRunAt());
    }
}
