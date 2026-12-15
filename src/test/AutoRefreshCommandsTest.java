// @file_purpose Tests for the auto_refresh_add/list/set CLI commands (schedule CRUD, ticket #1594)
// @keywords auto_refresh_add auto_refresh_list auto_refresh_set update_type setNowSecondsSupplier due_in
import lynxindex.*;
import lynxindex.commands.AutoRefreshListCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code auto_refresh_add}/{@code _list}/{@code _remove}/{@code _set} are
 * schedule CRUD only (ticket #1594) — no scheduler thread, no feature toggle. The DAL
 * ({@code AutoRefresh}, ticket #1592) already owns folder normalization/validation and the
 * interval_s floor; these tests exercise the commands' plumbing (source-name -> id resolution,
 * readable error surfacing, table output) around it.
 */
public class AutoRefreshCommandsTest {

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
    // auto_refresh_add
    // -------------------------------------------------------------------------

    @Test
    void add_wholeSource_succeedsWithRootFolder() throws Exception {
        addSource("alpha");

        String out = run("auto_refresh_add", "--source", "alpha", "--interval", "60");

        assertEquals(0, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("folder=<root>"), "Whole-source row must report <root>. Got: " + out);
        assertTrue(out.contains("interval=60s"), "Got: " + out);

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        assertEquals(1, dal.list().size());
        AutoRefresh.Entry row = dal.list().get(0);
        assertNull(row.folder());
        assertEquals(60, row.intervalS());
        assertTrue(row.enabled());
    }

    @Test
    void add_withFolder_normalizesAndPersists() throws Exception {
        addSource("alpha");
        Files.createDirectory(srcDir.resolve("docs"));

        String out = run("auto_refresh_add", "--source", "alpha", "--folder", "./docs/", "--interval", "120");

        assertEquals(0, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("folder=docs"), "Folder must be normalized. Got: " + out);

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        assertEquals("docs", dal.list().get(0).folder());
    }

    @Test
    void add_overlappingRows_bothAllowed() throws Exception {
        addSource("alpha");
        Files.createDirectory(srcDir.resolve("src2"));

        run("auto_refresh_add", "--source", "alpha", "--folder", "src2", "--interval", "60");
        run("auto_refresh_add", "--source", "alpha", "--interval", "3600");

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        assertEquals(2, dal.list().size(), "Overlapping rows for the same source must both be kept");
    }

    @Test
    void add_unknownSource_isRejectedWithReadableError() {
        String out = run("auto_refresh_add", "--source", "ghost", "--interval", "60");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("ghost") && out.toLowerCase().contains("not found"),
            "Must name the missing source. Got: " + out);

        assertDoesNotThrow(() -> {
            AutoRefresh dal = new AutoRefresh(Database.getConnection());
            assertEquals(0, dal.list().size(), "No row must be created on failure");
        });
    }

    @Test
    void add_badFolder_dotDot_isRejectedWithReadableError() {
        addSource("alpha");

        String out = run("auto_refresh_add", "--source", "alpha", "--folder", "../escape", "--interval", "60");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains(".."), "Must explain the '..' problem. Got: " + out);
    }

    @Test
    void add_badFolder_absolute_isRejectedWithReadableError() {
        addSource("alpha");

        String out = run("auto_refresh_add", "--source", "alpha", "--folder", "/etc", "--interval", "60");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.toLowerCase().contains("absolute"), "Must explain the absolute-path problem. Got: " + out);
    }

    @Test
    void add_badFolder_nonExistent_isRejectedWithReadableError() {
        addSource("alpha");

        String out = run("auto_refresh_add", "--source", "alpha", "--folder", "nope", "--interval", "60");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.toLowerCase().contains("not exist") || out.toLowerCase().contains("does not exist"),
            "Must explain the folder does not exist. Got: " + out);
    }

    @Test
    void add_intervalBelowFloor_isRejectedWithReasonWhy() {
        addSource("alpha");

        String out = run("auto_refresh_add", "--source", "alpha", "--interval", "30");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("60"), "Must mention the 60s floor. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // auto_refresh_list
    // -------------------------------------------------------------------------

    @Test
    void list_emptyTable_reportsNoRows() {
        String out = run("auto_refresh_list");
        assertTrue(out.toLowerCase().contains("no auto_refresh"), "Got: " + out);
    }

    @Test
    void list_neverRun_showsNeverAndDueNow() {
        addSource("alpha");
        run("auto_refresh_add", "--source", "alpha", "--interval", "60");

        String out = run("auto_refresh_list");

        assertTrue(out.contains("alpha"), "Got: " + out);
        assertTrue(out.contains("<root>"), "Got: " + out);
        assertTrue(out.contains("never"), "A never-run row must say 'never'. Got: " + out);
        assertTrue(out.contains(" - ") || out.contains("|-") || out.contains(" -\n") || out.contains("-  "),
            "A never-run row's status must render as '-' somewhere in the row. Got: " + out);
        assertTrue(out.contains("now"), "A never-run row is immediately due. Got: " + out);
    }

    @Test
    void list_dueInIsComputedFromInjectedClock() throws Exception {
        addSource("alpha");
        run("auto_refresh_add", "--source", "alpha", "--interval", "600");

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        long id = dal.list().get(0).id();
        long lastRun = 1_000_000L;
        // markRun advances next_run_at from the slot: pin the slot and the DAL clock to the run time
        try (var st = Database.getConnection().createStatement()) {
            st.executeUpdate("UPDATE auto_refresh SET next_run_at = " + lastRun + " WHERE id = " + id);
        }
        new AutoRefresh(Database.getConnection(), () -> lastRun, java.time.ZoneId.systemDefault()).markRun(id, lastRun, "ok");

        AutoRefreshListCommand cmd =
            (AutoRefreshListCommand) cli.getCommandRegistry().findCommand("auto_refresh_list");

        // 300s after last_run_at, 600s interval -> 300s still due.
        cmd.setNowSecondsSupplier(() -> lastRun + 300);
        String stillDue = run("auto_refresh_list");
        assertTrue(stillDue.contains("300s"), "Got: " + stillDue);

        // Past the interval -> due now.
        cmd.setNowSecondsSupplier(() -> lastRun + 900);
        String overdue = run("auto_refresh_list");
        assertTrue(overdue.contains("now"), "An overdue row must show 'now'. Got: " + overdue);
    }

    @Test
    void list_nonOkStatus_isVisuallyMarked() throws Exception {
        addSource("alpha");
        run("auto_refresh_add", "--source", "alpha", "--interval", "60");

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        long id = dal.list().get(0).id();
        dal.markRun(id, 1_000_000L, "error: boom");

        String out = run("auto_refresh_list");

        assertTrue(out.contains("!!"), "A non-ok status must stand out in plain-text output. Got: " + out);
        assertTrue(out.contains("error: boom"), "Got: " + out);
    }

    @Test
    void list_okStatus_isNotMarked() throws Exception {
        addSource("alpha");
        run("auto_refresh_add", "--source", "alpha", "--interval", "60");

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        long id = dal.list().get(0).id();
        dal.markRun(id, 1_000_000L, "ok");

        String out = run("auto_refresh_list");
        assertFalse(out.contains("!!"), "An 'ok' status must not be marked. Got: " + out);
    }

    @Test
    void list_folderMissingStatus_isVisuallyMarked() throws Exception {
        addSource("alpha");
        run("auto_refresh_add", "--source", "alpha", "--interval", "60");

        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        long id = dal.list().get(0).id();
        dal.markRun(id, 1_000_000L, "folder_missing");

        String out = run("auto_refresh_list");
        assertTrue(out.contains("!!"), "Got: " + out);
        assertTrue(out.contains("folder_missing"), "Got: " + out);
    }

    @Test
    void list_filterBySource_scopesRows() throws Exception {
        addSource("alpha");
        addSource("beta");
        run("auto_refresh_add", "--source", "alpha", "--interval", "60");
        run("auto_refresh_add", "--source", "beta", "--interval", "60");

        String out = run("auto_refresh_list", "--source", "alpha");

        assertTrue(out.contains("alpha"), "Got: " + out);
        assertFalse(out.contains("beta"), "Filtering by source must exclude the other source's rows. Got: " + out);
    }

    @Test
    void list_unknownSourceFilter_isRejectedWithReadableError() {
        String out = run("auto_refresh_list", "--source", "ghost");

        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.toLowerCase().contains("not found"), "Got: " + out);
    }

    // -------------------------------------------------------------------------
    // auto_refresh_set (replaces auto_refresh_enable / auto_refresh_disable, ticket 1740)
    // -------------------------------------------------------------------------

    @Test
    void set_enabledRoundTrip_flipsEnabledFlag() throws Exception {
        addSource("alpha");
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "60"));
        AutoRefresh dal = new AutoRefresh(Database.getConnection());
        assertTrue(dal.findById(id).enabled(), "New rows are enabled by default");

        String off = run("auto_refresh_set", "--id", String.valueOf(id), "--enabled", "false");
        assertEquals(0, cli.getExitCode(), "Got: " + off);
        assertFalse(dal.findById(id).enabled());

        String on = run("auto_refresh_set", "--id", String.valueOf(id), "--enabled", "true");
        assertEquals(0, cli.getExitCode(), "Got: " + on);
        assertTrue(dal.findById(id).enabled());
    }

    @Test
    void set_changesOnlyGivenOptions() throws Exception {
        addSource("alpha");
        Files.createDirectory(srcDir.resolve("sub"));
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "60"));
        AutoRefresh dal = new AutoRefresh(Database.getConnection());

        String out = run("auto_refresh_set", "--id", String.valueOf(id), "--interval", "300",
            "--folder", "./sub/", "--update_type", "git");
        assertEquals(0, cli.getExitCode(), "Got: " + out);
        AutoRefresh.Entry e = dal.findById(id);
        assertEquals(300, e.intervalS());
        assertEquals("sub", e.folder());
        assertEquals("git", e.updateType());
        assertTrue(e.enabled());

        // Only the interval given: folder and update_type are kept.
        run("auto_refresh_set", "--id", String.valueOf(id), "--interval", "120");
        e = dal.findById(id);
        assertEquals(120, e.intervalS());
        assertEquals("sub", e.folder());
        assertEquals("git", e.updateType());

        // Empty values clear folder and update_type.
        run("auto_refresh_set", "--id", String.valueOf(id), "--folder", "", "--update_type", "");
        assertEquals(0, cli.getExitCode());
        e = dal.findById(id);
        assertNull(e.folder());
        assertNull(e.updateType());
    }

    @Test
    void set_invalidValues_areRejected() throws Exception {
        addSource("alpha");
        long id = extractId(run("auto_refresh_add", "--source", "alpha", "--interval", "60"));
        String sid = String.valueOf(id);

        String out = run("auto_refresh_set", "--id", sid, "--interval", "59");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("60"), "Got: " + out);

        out = run("auto_refresh_set", "--id", sid, "--update_type", "svn");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("svn"), "Got: " + out);

        out = run("auto_refresh_set", "--id", sid, "--folder", "nope");
        assertEquals(1, cli.getExitCode(), "Got: " + out);

        out = run("auto_refresh_set", "--id", sid, "--folder", "../x");
        assertEquals(1, cli.getExitCode(), "Got: " + out);

        out = run("auto_refresh_set", "--id", sid);
        assertEquals(1, cli.getExitCode(), "No options must be rejected. Got: " + out);

        AutoRefresh.Entry e = new AutoRefresh(Database.getConnection()).findById(id);
        assertEquals(60, e.intervalS(), "Rejected updates must not change the row");
        assertNull(e.updateType());
    }

    @Test
    void set_unknownId_isRejectedWithReadableError() {
        String out = run("auto_refresh_set", "--id", "999999", "--enabled", "true");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
        assertTrue(out.contains("999999"), "Got: " + out);
    }

    @Test
    void enableAndDisableCommands_areGone() {
        assertNull(cli.getCommandRegistry().findCommand("auto_refresh_enable"));
        assertNull(cli.getCommandRegistry().findCommand("auto_refresh_disable"));
        assertNotNull(cli.getCommandRegistry().findCommand("auto_refresh_set"));
    }

    @Test
    void add_withUpdateType_andList_showsIt() throws Exception {
        addSource("alpha");
        String out = run("auto_refresh_add", "--source", "alpha", "--interval", "60", "--update_type", "git");
        assertEquals(0, cli.getExitCode(), "Got: " + out);
        long id = extractId(out);
        assertEquals("git", new AutoRefresh(Database.getConnection()).findById(id).updateType());
        String list = run("auto_refresh_list");
        assertTrue(list.contains("UPDATE") && list.contains("git"), "Got: " + list);

        out = run("auto_refresh_add", "--source", "alpha", "--interval", "60", "--update_type", "hg");
        assertEquals(1, cli.getExitCode(), "Got: " + out);
    }
}
