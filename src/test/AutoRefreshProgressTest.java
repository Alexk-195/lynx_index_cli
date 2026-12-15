// @file_purpose Tests for live auto-refresh progress: auto_refresh.progress columns, publishing from a background run, and display in auto_refresh_list / verify
// @keywords auto_refresh.progress progress_at setProgress clearAllProgress describeProgress refreshOneSource markRun
import lynxindex.*;
import lynxindex.commands.AutoRefreshListCommand;
import lynxindex.commands.RefreshCommand;
import lynxindex.refresh.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A background auto-refresh runs in the MCP server process, while {@code auto_refresh_list} and
 * {@code verify} are CLI-only and run in another — so the run's progress is published through the
 * {@code auto_refresh.progress}/{@code progress_at} columns (schema v9) and read back from there.
 */
@org.junit.jupiter.api.Tag("slow")
public class AutoRefreshProgressTest {

    @TempDir
    Path tempDir;

    private Path srcDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        baos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);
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
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private long addSourceWithSchedule(String name) throws Exception {
        Files.writeString(srcDir.resolve("a.c"), "int main(void) { return 0; }\n");
        String out = run("add_source", srcDir.toString(), "--source", name);
        assertEquals(0, cli.getExitCode(), "Fixture setup must succeed. Got: " + out);
        run("auto_refresh_add", "--source", name, "--interval", "60");
        return new AutoRefresh(Database.getConnection()).list().get(0).id();
    }

    // -------------------------------------------------------------------------
    // describeProgress
    // -------------------------------------------------------------------------

    @Test
    void describeProgress_formatsPercentageCountsAndUnknownTotal() {
        assertEquals("reconciling 42% (42/100 files)",
            RefreshProgress.describeProgress("reconciling", 42, 100, "files"));
        assertEquals("scanning (1200 files)",
            RefreshProgress.describeProgress("scanning", 1200, -1, "files"));
        assertEquals("verifying Meilisearch",
            RefreshProgress.describeProgress("verifying Meilisearch", -1, -1, null));
        assertEquals("pruning 100%", RefreshProgress.describeProgress("pruning", 0, 0, "files"));
    }

    // -------------------------------------------------------------------------
    // DAL
    // -------------------------------------------------------------------------

    @Test
    void dal_setProgress_isReadBack_andMarkRunClearsIt() throws Exception {
        long id = addSourceWithSchedule("alpha");
        AutoRefresh dal = new AutoRefresh(Database.getConnection());

        dal.setProgress(id, "reconciling 10% (1/10 files)", 1234L);
        AutoRefresh.Entry row = dal.findById(id);
        assertEquals("reconciling 10% (1/10 files)", row.progress());
        assertEquals(1234L, row.progressAt());

        dal.markRun(id, 2000L, "ok");
        row = dal.findById(id);
        assertNull(row.progress(), "Finishing a run must clear its progress");
        assertNull(row.progressAt());
    }

    @Test
    void dal_clearAllProgress_dropsStaleProgress() throws Exception {
        long id = addSourceWithSchedule("alpha");
        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        dal.setProgress(id, "queued", 1L);

        assertEquals(1, dal.clearAllProgress());
        assertNull(dal.findById(id).progress());
    }

    // -------------------------------------------------------------------------
    // Migration v8 -> v9
    // -------------------------------------------------------------------------

    @Test
    void migration_v8ToV9_addsProgressColumns() throws Exception {
        Database.close();
        Path dbPath = tempDir.resolve("v8.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());
        Database.close();
        // Turn the fresh DB back into a v8 one: drop the two columns and the version stamp.
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement()) {
            s.execute("ALTER TABLE auto_refresh DROP COLUMN progress");
            s.execute("ALTER TABLE auto_refresh DROP COLUMN progress_at");
            s.execute("ALTER TABLE projects DROP COLUMN max_file_kb");
            s.execute("PRAGMA user_version = 8");
        }

        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        List<String> cols = new ArrayList<>();
        try (Statement s = Database.getConnection().createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(auto_refresh)")) {
            while (rs.next()) cols.add(rs.getString("name"));
        }
        assertTrue(cols.contains("progress"), "Got columns: " + cols);
        assertTrue(cols.contains("progress_at"), "Got columns: " + cols);
        try (Statement s = Database.getConnection().createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM pragma_table_info('projects') WHERE name = 'max_file_kb'")) {
            assertEquals(1, rs.getInt(1), "v8→v9 must add projects.max_file_kb");
        }
    }

    // -------------------------------------------------------------------------
    // Publishing from a run
    // -------------------------------------------------------------------------

    @Test
    void refreshOneSource_reportsPhasesToListener() throws Exception {
        addSourceWithSchedule("alpha");
        Files.writeString(srcDir.resolve("b.c"), "int b;\n");

        List<String> phases = new ArrayList<>();
        RefreshCommand.refreshOneSource(cli, "alpha", null, 512, new MeiliGate(),
            null, () -> {}, false, (phase, done, total, unit) -> {
                if (!phases.contains(phase)) phases.add(phase);
            });

        assertEquals(List.of("scanning", "reconciling"), phases.subList(0, 2),
            "Got phases: " + phases);
    }

    @Test
    void scheduler_marksQueued_thenRunClearsProgress() throws Exception {
        long id = addSourceWithSchedule("alpha");
        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        AutoRefreshScheduler scheduler = new AutoRefreshScheduler(cli, 60_000L,
            () -> System.currentTimeMillis() / 1000L);

        // Occupy the exclusive lane so the AUTO request waits in the queue (ticket 1974).
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        cli.getRequestScheduler().submit(RequestScheduler.Origin.PROMPT, "blocker", CommandLane.EXCLUSIVE,
            null, r -> { started.countDown(); release.await(); });
        assertTrue(started.await(10, java.util.concurrent.TimeUnit.SECONDS));
        try {
            assertEquals(List.of(id), scheduler.tick());
            assertEquals("queued", dal.findById(id).progress(),
                "A submitted row waiting for the runner must show as queued");
        } finally {
            release.countDown();
        }

        TestWait.waitUntil("the run finished and left no progress", () -> {
            try {
                AutoRefresh.Entry e = dal.findById(id);
                return e.lastStatus() != null && e.progress() == null;
            } catch (Exception e) { return false; }
        }, 10, 10);
        AutoRefresh.Entry row = dal.findById(id);
        assertEquals("ok", row.lastStatus());
        assertNull(row.progress(), "A finished run must leave no progress behind");
    }

    // -------------------------------------------------------------------------
    // Display
    // -------------------------------------------------------------------------

    @Test
    void autoRefreshList_showsProgressWithAge() throws Exception {
        long id = addSourceWithSchedule("alpha");
        new AutoRefresh(Database.getConnection()).setProgress(id, "reconciling 42% (42/100 files)", 1_000L);
        AutoRefreshListCommand cmd =
            (AutoRefreshListCommand) cli.getCommandRegistry().findCommand("auto_refresh_list");
        cmd.setNowSecondsSupplier(() -> 1_005L);

        String out = run("auto_refresh_list");

        assertTrue(out.contains("PROGRESS"), "Got: " + out);
        assertTrue(out.contains("reconciling 42% (42/100 files), 5s ago"), "Got: " + out);
    }

    @Test
    void autoRefreshList_idleRowShowsDash() throws Exception {
        addSourceWithSchedule("alpha");
        String out = run("auto_refresh_list");
        assertFalse(out.contains("s ago"), "Idle row must not show progress. Got: " + out);
    }
}
