// @file_purpose Tests for the cron mode of the auto_refresh_add/set/list CLI commands (SCHEDULE, NEXT, DUE_IN, mode switching, ticket 2273)
// @keywords cron SCHEDULE NEXT DUE_IN auto_refresh_add auto_refresh_set auto_refresh_list StatusAutoRefreshSection setNowSecondsSupplier bad cron
import lynxindex.*;
import lynxindex.commands.AutoRefreshListCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Cron-mode tests of the schedule CRUD commands; the interval-mode ones live in {@code AutoRefreshCommandsTest}. */
public class AutoRefreshCronCommandsTest {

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

    private void addSource(String name) {
        String out = run("add_source", srcDir.toString(), "--source", name);
        assertEquals(0, cli.getExitCode(), "Test fixture setup must succeed. Got: " + out);
    }

    private static long extractId(String out) {
        // "Added auto_refresh row <id> for source ..."
        String[] parts = out.trim().split("\\s+");
        for (int i = 0; i < parts.length - 1; i++) {
            if (parts[i].equals("row")) return Long.parseLong(parts[i + 1]);
        }
        fail("Could not find row id in output: " + out);
        return -1;
    }

    // -------------------------------------------------------------------------
    // --cron (ticket 2273)
    // -------------------------------------------------------------------------

    @Test
    void add_cron_createsCronRow_andListShowsScheduleAndNext() throws Exception {
        addSource("alpha");
        String out = run("auto_refresh_add", "--source", "alpha", "--cron", "0 1/6 * * *");
        assertEquals(0, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("cron=0 1/6 * * *"), "Got: " + out);
        AutoRefresh.Entry e = new AutoRefresh(Database.getConnection()).findById(extractId(out));
        assertTrue(e.isCron());
        assertNull(e.intervalS());
        assertEquals("0 1/6 * * *", e.cron());

        long now = e.nextRunAt() - 1000;
        AutoRefreshListCommand cmd = (AutoRefreshListCommand) cli.getCommandRegistry().findCommand("auto_refresh_list");
        cmd.setNowSecondsSupplier(() -> now);
        String list = run("auto_refresh_list");
        assertTrue(list.contains("SCHEDULE") && list.contains("NEXT") && list.contains("DUE_IN"), list);
        assertTrue(list.contains("cron 0 1/6 * * *"), list);
        assertTrue(list.contains("1000s"), "DUE_IN from next_run_at. Got: " + list);
        String expectedNext = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
            .format(java.time.Instant.ofEpochSecond(e.nextRunAt()).atZone(java.time.ZoneId.systemDefault()));
        assertTrue(list.contains(expectedNext), "NEXT local time. Got: " + list);
    }

    @Test
    void add_neitherOrBothIntervalAndCron_isRejected() {
        addSource("alpha");
        String out = run("auto_refresh_add", "--source", "alpha");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("exactly one") && out.contains("neither"), out);
        out = run("auto_refresh_add", "--source", "alpha", "--interval", "60", "--cron", "0 * * * *");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("exactly one") && out.contains("both"), out);
    }

    @Test
    void add_badCron_isRejectedNamingTheField() {
        addSource("alpha");
        String out = run("auto_refresh_add", "--source", "alpha", "--cron", "0 25 * * *");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.toLowerCase().contains("hour"), "Must name the field. Got: " + out);
    }

    @Test
    void set_switchesModeBetweenCronAndInterval_andRejectsBadCron() throws Exception {
        addSource("alpha");
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "3600"));
        AutoRefresh dal = new AutoRefresh(Database.getConnection());

        String out = run("auto_refresh_set", "--id", String.valueOf(id), "--cron", "@daily");
        assertEquals(0, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("cron=@daily"), out);
        assertTrue(dal.findById(id).isCron());
        assertNull(dal.findById(id).intervalS());

        out = run("auto_refresh_set", "--id", String.valueOf(id), "--cron", "0 99 * * *");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.toLowerCase().contains("hour"), out);
        assertEquals("@daily", dal.findById(id).cron(), "Rejected cron must not change the row");

        out = run("auto_refresh_set", "--id", String.valueOf(id), "--interval", "1800");
        assertEquals(0, cli.getExitCode(), "Got: " + out);
        AutoRefresh.Entry e = dal.findById(id);
        assertFalse(e.isCron());
        assertEquals(1800, e.intervalS());
        assertNull(e.cron());

        out = run("auto_refresh_set", "--id", String.valueOf(id), "--interval", "1800", "--cron", "@daily");
        assertEquals(1, cli.getExitCode(), "Both must be rejected. Got: " + out);
    }

    @Test
    @org.junit.jupiter.api.Tag("serial") // timing threshold: runs alone after the parallel phase (ticket 3360)
    void statusSection_showsScheduleAndNextRunBasedDueIn_forCronRow() throws Exception {
        addSource("alpha");
        run("auto_refresh_add", "--source", "alpha", "--cron", "0 1/6 * * *");
        run("auto_refresh_add", "--source", "alpha", "--interval", "600");
        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        AutoRefresh.Entry cron = dal.list().get(0);
        LynxIndexConfiguration cfg = new LynxIndexConfiguration();
        cfg.auto_refresh_enabled = "True";
        var res = lynxindex.status.StatusAutoRefreshSection.collect(cfg, Database.getConnection(), cron.nextRunAt() - 90);
        String all = String.join("\n", res.lines());
        assertTrue(all.contains("cron 0 1/6 * * *") && all.contains("due in: 90s"), all);
        assertTrue(all.contains("every 600s") && all.contains("due in: now"), all);
    }
}
