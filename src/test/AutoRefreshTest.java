// @file_purpose Unit tests for AutoRefresh DAL: CRUD, folder normalization/validation, interval floor, markRun.
// @keywords AutoRefresh add listEnabled listBySource remove setEnabled markRun normalizeFolder folder_missing interval_s
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class AutoRefreshTest {

    @TempDir
    Path tempDir;

    private Path srcDir;
    private Projects projects;
    private Nodes nodes;
    private AutoRefresh autoRefresh;
    private long sourceId;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("repo");
        Files.createDirectories(srcDir.resolve("src"));
        Files.createDirectories(srcDir.resolve("src2"));
        Files.createDirectories(srcDir.resolve("docs"));

        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        var conn = Database.getConnection();
        projects = new Projects(conn);
        nodes = new Nodes(conn);
        autoRefresh = new AutoRefresh(conn);

        sourceId = Database.inTransaction(() ->
            projects.ensureWithRootNode("myrepo", srcDir.toString(), nodes)).id();
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    // -------------------------------------------------------------------------
    // add() — happy path, whole-root vs. folder
    // -------------------------------------------------------------------------

    @Test
    void add_wholeRoot_nullFolder_roundTrips() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, null, 120));
        assertTrue(e.id() > 0);
        assertEquals(sourceId, e.sourceId());
        assertNull(e.folder());
        assertEquals(120, e.intervalS());
        assertTrue(e.enabled());
        assertNull(e.lastRunAt());
        assertNull(e.lastStatus());
    }

    @Test
    void add_blankFolder_treatedAsWholeRoot() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "", 60));
        assertNull(e.folder());
    }

    @Test
    void add_validSubfolder_isStored() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "src", 90));
        assertEquals("src", e.folder());
    }

    @Test
    void add_unknownSourceId_rejected() {
        assertThrows(SQLException.class, () ->
            Database.inTransaction(() -> autoRefresh.add(999_999, null, 60)));
    }

    // -------------------------------------------------------------------------
    // folder normalization
    // -------------------------------------------------------------------------

    @Test
    void add_folder_trailingSlash_normalizedToBareName() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "src/", 60));
        assertEquals("src", e.folder());
    }

    @Test
    void add_folder_leadingDotSlash_normalizedToBareName() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "./src", 60));
        assertEquals("src", e.folder());
    }

    @Test
    void add_folder_repeatedSlashesCollapsed() throws Exception {
        Files.createDirectories(srcDir.resolve("src/x"));
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "src//x", 60));
        assertEquals("src/x", e.folder());
    }

    @Test
    void add_folder_dotDotSegment_rejected() {
        SQLException ex = assertThrows(SQLException.class, () ->
            Database.inTransaction(() -> autoRefresh.add(sourceId, "../x", 60)));
        assertTrue(ex.getMessage().contains(".."));
    }

    @Test
    void add_folder_dotDotInMiddle_rejected() {
        assertThrows(SQLException.class, () ->
            Database.inTransaction(() -> autoRefresh.add(sourceId, "src/../x", 60)));
    }

    @Test
    void add_folder_absolutePath_rejected() {
        SQLException ex = assertThrows(SQLException.class, () ->
            Database.inTransaction(() -> autoRefresh.add(sourceId, "/abs", 60)));
        assertTrue(ex.getMessage().toLowerCase().contains("absolute")
            || ex.getMessage().toLowerCase().contains("relative"));
    }

    @Test
    void add_folder_notOnDisk_rejected() {
        assertThrows(SQLException.class, () ->
            Database.inTransaction(() -> autoRefresh.add(sourceId, "nonexistent", 60)));
    }

    @Test
    void add_folder_siblingWithSharedPrefix_isNotConfusedWithParent() throws Exception {
        // "src2" is a real, separate directory from "src" — must be accepted on its own.
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "src2", 60));
        assertEquals("src2", e.folder());
    }

    // -------------------------------------------------------------------------
    // interval_s floor
    // -------------------------------------------------------------------------

    @Test
    void add_intervalBelow60_rejected() {
        assertThrows(SQLException.class, () ->
            Database.inTransaction(() -> autoRefresh.add(sourceId, null, 59)));
    }

    @Test
    void add_intervalExactly60_accepted() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, null, 60));
        assertEquals(60, e.intervalS());
    }

    // -------------------------------------------------------------------------
    // list() / listEnabled() / listBySource()
    // -------------------------------------------------------------------------

    @Test
    void list_returnsAllRowsAcrossSources() throws Exception {
        long otherSourceId = Database.inTransaction(() ->
            projects.ensureWithRootNode("other", tempDir.resolve("other").toString(), nodes)).id();
        Files.createDirectories(tempDir.resolve("other"));

        Database.inTransaction(() -> {
            autoRefresh.add(sourceId, null, 60);
            autoRefresh.add(otherSourceId, null, 60);
        });

        assertEquals(2, autoRefresh.list().size());
    }

    @Test
    void listEnabled_excludesDisabledRows() throws Exception {
        AutoRefresh.Entry a = Database.inTransaction(() -> autoRefresh.add(sourceId, "src", 60));
        AutoRefresh.Entry b = Database.inTransaction(() -> autoRefresh.add(sourceId, "docs", 60));
        autoRefresh.setEnabled(b.id(), false);

        List<AutoRefresh.Entry> enabled = autoRefresh.listEnabled();
        assertEquals(1, enabled.size());
        assertEquals(a.id(), enabled.get(0).id());
    }

    @Test
    void listBySource_scopesToOneSource() throws Exception {
        Files.createDirectories(tempDir.resolve("other"));
        long otherSourceId = Database.inTransaction(() ->
            projects.ensureWithRootNode("other", tempDir.resolve("other").toString(), nodes)).id();

        Database.inTransaction(() -> {
            autoRefresh.add(sourceId, null, 60);
            autoRefresh.add(sourceId, "src", 60);
            autoRefresh.add(otherSourceId, null, 60);
        });

        assertEquals(2, autoRefresh.listBySource(sourceId).size());
        assertEquals(1, autoRefresh.listBySource(otherSourceId).size());
    }

    // -------------------------------------------------------------------------
    // remove() / setEnabled()
    // -------------------------------------------------------------------------

    @Test
    void remove_existingRow_deletesIt() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, null, 60));
        assertTrue(autoRefresh.remove(e.id()));
        assertNull(autoRefresh.findById(e.id()));
    }

    @Test
    void remove_unknownId_returnsFalse() throws Exception {
        assertFalse(autoRefresh.remove(999_999));
    }

    @Test
    void setEnabled_togglesFlag() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, null, 60));
        assertTrue(autoRefresh.setEnabled(e.id(), false));
        assertFalse(autoRefresh.findById(e.id()).enabled());
        assertTrue(autoRefresh.setEnabled(e.id(), true));
        assertTrue(autoRefresh.findById(e.id()).enabled());
    }

    @Test
    void setEnabled_unknownId_returnsFalse() throws Exception {
        assertFalse(autoRefresh.setEnabled(999_999, false));
    }

    // -------------------------------------------------------------------------
    // markRun()
    // -------------------------------------------------------------------------

    @Test
    void markRun_writesLastRunAtAndStatus() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, null, 60));
        long now = 1_700_000_000L;
        assertTrue(autoRefresh.markRun(e.id(), now, "ok"));

        AutoRefresh.Entry updated = autoRefresh.findById(e.id());
        assertEquals(now, updated.lastRunAt());
        assertEquals("ok", updated.lastStatus());
    }

    @Test
    void markRun_errorStatus_alwaysAdvancesLastRunAt() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, null, 60));
        autoRefresh.markRun(e.id(), 100L, "ok");
        autoRefresh.markRun(e.id(), 200L, "error: boom");

        AutoRefresh.Entry updated = autoRefresh.findById(e.id());
        assertEquals(200L, updated.lastRunAt());
        assertEquals("error: boom", updated.lastStatus());
    }

    @Test
    void markRun_folderMissingStatus() throws Exception {
        AutoRefresh.Entry e = Database.inTransaction(() -> autoRefresh.add(sourceId, "src", 60));
        autoRefresh.markRun(e.id(), 300L, "folder_missing");

        AutoRefresh.Entry updated = autoRefresh.findById(e.id());
        assertEquals("folder_missing", updated.lastStatus());
    }

    @Test
    void markRun_unknownId_returnsFalse() throws Exception {
        assertFalse(autoRefresh.markRun(999_999, 1L, "ok"));
    }

    // -------------------------------------------------------------------------
    // Cron rows and next_run_at (ticket 2272)
    // -------------------------------------------------------------------------

    private static final java.time.ZoneId UTC = java.time.ZoneOffset.UTC;
    private long clockNow = 1_700_000_000L; // 2023-11-14T22:13:20Z

    private AutoRefresh clocked() {
        return new AutoRefresh(Database.getConnection(), () -> clockNow, UTC);
    }

    @Test
    void add_cron_storesVerbatimAndWaitsForFirstSlot() throws Exception {
        AutoRefresh.Entry e = clocked().add(sourceId, null, null, "  @daily ", null);
        assertEquals("@daily", e.cron());
        assertNull(e.intervalS());
        assertTrue(e.isCron());
        assertEquals(1_700_006_400L, e.nextRunAt()); // 2023-11-15T00:00:00Z
        assertEquals(e, clocked().findById(e.id()));
        assertFalse(AutoRefreshScheduler.isDue(e, clockNow));
    }

    @Test
    void add_interval_isDueImmediately() throws Exception {
        AutoRefresh.Entry e = clocked().add(sourceId, null, 600, null, null);
        assertNull(e.cron());
        assertEquals(clockNow, e.nextRunAt());
        assertTrue(AutoRefreshScheduler.isDue(e, clockNow));
    }

    @Test
    void add_requiresExactlyOneOfIntervalAndCron() {
        assertThrows(SQLException.class, () -> clocked().add(sourceId, null, null, null, null));
        assertThrows(SQLException.class, () -> clocked().add(sourceId, null, 600, "@daily", null));
    }

    @Test
    void add_invalidCron_rejectedNamingField() throws Exception {
        SQLException e = assertThrows(SQLException.class, () -> clocked().add(sourceId, null, null, "0 24 * * *", null));
        assertTrue(e.getMessage().contains("hour"), e.getMessage());
        assertThrows(SQLException.class, () -> clocked().add(sourceId, null, null, "0 0 31 2 *", null));
        assertTrue(autoRefresh.list().isEmpty());
    }

    @Test
    void add_cron_doesNotApplyIntervalFloor() throws Exception {
        assertNotNull(clocked().add(sourceId, null, null, "* * * * *", null));
        assertThrows(SQLException.class, () -> clocked().add(sourceId, null, 59, null, null));
    }

    @Test
    void update_switchModes_clearsOtherFieldAndRecomputes() throws Exception {
        AutoRefresh ar = clocked();
        AutoRefresh.Entry e = ar.add(sourceId, null, 600, null, null);

        assertTrue(ar.update(e.id(), null, "0 1/6 * * *", false, null, null, false, null));
        AutoRefresh.Entry c = ar.findById(e.id());
        assertNull(c.intervalS());
        assertEquals("0 1/6 * * *", c.cron());
        assertEquals(1_700_010_000L, c.nextRunAt()); // 2023-11-15T01:00:00Z

        clockNow += 100;
        assertTrue(ar.update(e.id(), 900, null, false, null, null, false, null));
        AutoRefresh.Entry i = ar.findById(e.id());
        assertEquals(900, i.intervalS());
        assertNull(i.cron());
        assertEquals(clockNow, i.nextRunAt());
    }

    @Test
    void update_bothIntervalAndCron_rejected_invalidCronRejected() throws Exception {
        AutoRefresh ar = clocked();
        AutoRefresh.Entry e = ar.add(sourceId, null, 600, null, null);
        assertThrows(SQLException.class, () -> ar.update(e.id(), 900, "@daily", false, null, null, false, null));
        assertThrows(SQLException.class, () -> ar.update(e.id(), null, "bogus", false, null, null, false, null));
        assertThrows(SQLException.class, () -> ar.update(e.id(), 10, null, false, null, null, false, null));
        AutoRefresh.Entry same = ar.findById(e.id());
        assertEquals(600, same.intervalS());
        assertNull(same.cron());
    }

    @Test
    void update_intervalOnIntervalRow_keepsPositionFromLastRun() throws Exception {
        AutoRefresh ar = clocked();
        AutoRefresh.Entry e = ar.add(sourceId, null, 600, null, null);
        ar.markRun(e.id(), clockNow, "ok");
        ar.update(e.id(), 1200, null, false, null, null, false, null);
        assertEquals(clockNow + 1200, ar.findById(e.id()).nextRunAt());
    }

    @Test
    void reEnable_recomputesFromNow() throws Exception {
        AutoRefresh ar = clocked();
        AutoRefresh.Entry cron = ar.add(sourceId, null, null, "@daily", null);
        AutoRefresh.Entry iv = ar.add(sourceId, null, 600, null, null);
        ar.setEnabled(cron.id(), false);
        ar.setEnabled(iv.id(), false);
        clockNow += 10 * 86_400L; // long pause
        ar.setEnabled(cron.id(), true);
        ar.update(iv.id(), null, null, false, null, true, false, null);
        assertEquals(CronSchedule.parse("@daily").nextAfter(clockNow, UTC), ar.findById(cron.id()).nextRunAt());
        assertEquals(clockNow, ar.findById(iv.id()).nextRunAt());
    }

    @Test
    void requestRun_setsNextRunAtNow_keepsLastRun() throws Exception {
        AutoRefresh ar = clocked();
        AutoRefresh.Entry e = ar.add(sourceId, null, null, "@daily", null);
        ar.markRun(e.id(), clockNow, "ok");
        assertTrue(ar.requestRun(e.id(), clockNow + 5));
        AutoRefresh.Entry t = ar.findById(e.id());
        assertEquals(clockNow + 5, t.nextRunAt());
        assertEquals(clockNow, t.lastRunAt());
        assertEquals("ok", t.lastStatus());
    }

    @Test
    void markRun_intervalAdvancesFromSlot_cronFromMaxSlotNow() throws Exception {
        AutoRefresh ar = clocked();
        AutoRefresh.Entry iv = ar.add(sourceId, null, 600, null, null); // slot = clockNow
        AutoRefresh.Entry cron = ar.add(sourceId, null, null, "0 * * * *", null);
        long slot = cron.nextRunAt();

        clockNow += 100; // iv ran 100 s: no drift
        ar.markRun(iv.id(), clockNow, "ok");
        assertEquals(1_700_000_000L + 600, ar.findById(iv.id()).nextRunAt());

        clockNow = slot + 3 * 3600 + 30; // cron missed three slots: one catch-up run, then back on the grid
        ar.markRun(cron.id(), clockNow, "error: boom");
        assertEquals(slot + 4 * 3600, ar.findById(cron.id()).nextRunAt());
        assertEquals("error: boom", ar.findById(cron.id()).lastStatus());

        // interval overrun / missed many slots: skip to the next future slot on the grid
        ar.markRun(iv.id(), clockNow, "folder_missing");
        long next = ar.findById(iv.id()).nextRunAt();
        assertTrue(next > clockNow && next <= clockNow + 600);
        assertEquals(0, (next - 1_700_000_000L) % 600);
    }
}
