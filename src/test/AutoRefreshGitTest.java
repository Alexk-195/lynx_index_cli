// @file_purpose Tests for auto_refresh update_type 'git': pull in source root, HEAD vs per-row last_revision, unchanged skip, pull-failure warning (ticket 1740)
// @keywords AutoRefreshTask GitUpdater git pull ff-only update_type unchanged source_revision bare remote
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** All git traffic is between local temp directories (a bare "remote", a pusher clone, the source clone). */
@org.junit.jupiter.api.Tag("slow")
public class AutoRefreshGitTest {

    @TempDir
    Path tempDir;

    private Path bare;
    private Path pusher;
    private Path clone;
    private LynxIndexCLI cli;
    private ByteArrayOutputStream baos;
    private AutoRefresh autoRefresh;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        // clock 0: new interval rows get next_run_at = 0, i.e. are due at the tests' small fake tick times
        autoRefresh = new AutoRefresh(Database.getConnection(), () -> 0L, java.time.ZoneOffset.UTC);
        projects = new Projects(Database.getConnection());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));

        Path work = tempDir.resolve("git");
        Files.createDirectories(work);
        bare = work.resolve("remote.git");
        pusher = work.resolve("pusher");
        clone = work.resolve("clone");
        git(work, "init", "--bare", "-b", "main", bare.toString());
        git(work, "clone", bare.toString(), pusher.toString());
        Files.writeString(pusher.resolve("a.c"), "int a(void) { return 1; }\n");
        commitAll(pusher, "first");
        git(pusher, "push", "origin", "HEAD:main");
        git(work, "clone", "-b", "main", bare.toString(), clone.toString());
    }

    @AfterEach
    void tearDown() {
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private static String git(Path dir, String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, p.exitValue(), "git " + String.join(" ", args) + " failed: " + out);
        return out;
    }

    private static void commitAll(Path dir, String msg) throws Exception {
        git(dir, "add", "-A");
        git(dir, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", msg);
    }

    private long addSource(String name) throws Exception {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(new String[] {"add_source", clone.toString(), "--source", name});
        cli.runNonInteractive();
        assertEquals(0, cli.getExitCode(), baos.toString());
        return projects.findByName(name).id();
    }

    private void tickAt(long now, long rowId) throws Exception {
        new AutoRefreshScheduler(cli, 1000L, () -> now).tick();
        TestWait.waitUntil("row " + rowId + " records a run at " + now, () -> {
            try {
                AutoRefresh.Entry e = autoRefresh.findById(rowId);
                return e.lastRunAt() != null && e.lastRunAt() == now;
            } catch (Exception e) { return false; }
        }, 10, 5);
    }

    @Test
    void gitRow_pullsNewCommit_refreshesOnlyWhenHeadChanged() throws Exception {
        long sid = addSource("g");
        AutoRefresh.Entry row = autoRefresh.add(sid, null, 60, "git");
        String rev0 = projects.findById(sid).sourceRevision();
        assertNotNull(rev0, "add_source records the clone's HEAD");

        // First run: the row has no last_revision yet (NULL = changed) -> refreshed, revision recorded.
        assertNull(row.lastRevision());
        tickAt(2000L, row.id());
        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
        assertEquals(rev0, autoRefresh.findById(row.id()).lastRevision());

        // Nothing new upstream -> skipped.
        tickAt(5000L, row.id());
        assertEquals("ok (unchanged)", autoRefresh.findById(row.id()).lastStatus());

        // New upstream commit -> pulled into the clone and refreshed.
        Files.writeString(pusher.resolve("b.c"), "int b(void) { return 2; }\n");
        commitAll(pusher, "second");
        git(pusher, "push", "origin", "HEAD:main");
        tickAt(10000L, row.id());
        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
        assertTrue(Files.exists(clone.resolve("b.c")), "pull must have run in the source root");
        String rev1 = projects.findById(sid).sourceRevision();
        assertNotEquals(rev0, rev1);
        assertEquals(rev1, autoRefresh.findById(row.id()).lastRevision());

        // Again nothing new.
        tickAt(20000L, row.id());
        assertEquals("ok (unchanged)", autoRefresh.findById(row.id()).lastStatus());
        assertEquals(20000L, autoRefresh.findById(row.id()).lastRunAt());
    }

    @Test
    void gitRow_withFolder_pullsInSourceRoot() throws Exception {
        Files.createDirectories(pusher.resolve("sub"));
        Files.writeString(pusher.resolve("sub/c.c"), "int c(void) { return 3; }\n");
        commitAll(pusher, "sub");
        git(pusher, "push", "origin", "HEAD:main");
        git(clone, "pull", "--ff-only");
        long sid = addSource("gf");
        AutoRefresh.Entry row = autoRefresh.add(sid, "sub", 60, "git");

        Files.writeString(pusher.resolve("top.c"), "int top(void) { return 4; }\n");
        commitAll(pusher, "top");
        git(pusher, "push", "origin", "HEAD:main");
        tickAt(5000L, row.id());

        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
        assertTrue(Files.exists(clone.resolve("top.c")), "git runs in the source root, not the row folder");
    }

    @Test
    void gitRow_nullSourceRevision_countsAsChanged() throws Exception {
        long sid = addSource("gn");
        projects.updateSourceRevision(sid, null);
        AutoRefresh.Entry row = autoRefresh.add(sid, null, 60, "git");
        tickAt(5000L, row.id());
        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
        assertNotNull(projects.findById(sid).sourceRevision());
    }

    @Test
    void gitRow_pullFails_stillRefreshesWithWarning() throws Exception {
        long sid = addSource("gx");
        AutoRefresh.Entry row = autoRefresh.add(sid, null, 60, "git");
        // Break the remote.
        git(clone, "remote", "set-url", "origin", tempDir.resolve("does-not-exist.git").toString());
        // Local change so the refresh has visible work.
        Files.writeString(clone.resolve("local.c"), "int l(void) { return 5; }\n");

        tickAt(5000L, row.id());

        String status = autoRefresh.findById(row.id()).lastStatus();
        assertTrue(status.startsWith("ok (git pull failed: "), "Got: " + status);
        assertFalse(status.contains("\n"));
        assertTrue(status.length() < 300);
    }

    @Test
    void gitRow_notAGitRepo_refreshesWithWarning() throws Exception {
        Path plain = tempDir.resolve("plain");
        Files.createDirectories(plain);
        Files.writeString(plain.resolve("p.c"), "int p(void) { return 6; }\n");
        baos.reset();
        cli.initializeArgs(new String[] {"add_source", plain.toString(), "--source", "plain"});
        cli.runNonInteractive();
        long sid = projects.findByName("plain").id();
        AutoRefresh.Entry row = autoRefresh.add(sid, null, 60, "git");

        tickAt(5000L, row.id());

        assertTrue(autoRefresh.findById(row.id()).lastStatus().startsWith("ok (git pull failed: "),
            autoRefresh.findById(row.id()).lastStatus());
    }

    @Test
    void nonGitRow_behavesAsBefore() throws Exception {
        long sid = addSource("gn2");
        AutoRefresh.Entry row = autoRefresh.add(sid, null, 60);
        Files.writeString(pusher.resolve("z.c"), "int z(void) { return 7; }\n");
        commitAll(pusher, "z");
        git(pusher, "push", "origin", "HEAD:main");

        tickAt(5000L, row.id());

        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
        assertFalse(Files.exists(clone.resolve("z.c")), "no update_type -> no git pull");
    }

    @Test
    void updateType_validation() throws Exception {
        assertNull(AutoRefresh.normalizeUpdateType(null));
        assertNull(AutoRefresh.normalizeUpdateType("  "));
        assertEquals("git", AutoRefresh.normalizeUpdateType("GIT"));
        assertThrows(java.sql.SQLException.class, () -> AutoRefresh.normalizeUpdateType("svn"));
    }

    @Test
    void gitUpdater_pull_reportsFailureOutsideRepo() {
        GitUpdater.PullResult r = GitUpdater.pull(tempDir.resolve("git").resolve("nonexistent-dir"), 10);
        assertFalse(r.ok());
        assertFalse(r.message().isBlank());
    }

    private void waitRun(long rowId, long now) throws Exception {
        TestWait.waitUntil("row " + rowId + " records a run at " + now, () -> {
            try {
                AutoRefresh.Entry e = autoRefresh.findById(rowId);
                return e.lastRunAt() != null && e.lastRunAt() == now;
            } catch (Exception e) { return false; }
        }, 10, 5);
    }

    private void pushNewCommit(String file) throws Exception {
        Files.writeString(pusher.resolve(file), "int " + file.replace('.', '_').replace('/', '_') + "(void) { return 1; }\n");
        commitAll(pusher, "add " + file);
        git(pusher, "push", "origin", "HEAD:main");
    }

    @Test
    void twoRowsOfOneSource_eachRefreshOncePerUpstreamChange() throws Exception {
        Files.createDirectories(pusher.resolve("d1"));
        Files.createDirectories(pusher.resolve("d2"));
        Files.writeString(pusher.resolve("d1/x.c"), "int x(void) { return 1; }\n");
        Files.writeString(pusher.resolve("d2/y.c"), "int y(void) { return 2; }\n");
        commitAll(pusher, "dirs");
        git(pusher, "push", "origin", "HEAD:main");
        git(clone, "pull", "--ff-only");
        long sid = addSource("two");
        AutoRefresh.Entry r1 = autoRefresh.add(sid, "d1", 60, "git");
        AutoRefresh.Entry r2 = autoRefresh.add(sid, "d2", 60, "git");

        tickAt(5000L, r1.id());
        waitRun(r2.id(), 5000L);
        assertEquals("ok", autoRefresh.findById(r1.id()).lastStatus());
        assertEquals("ok", autoRefresh.findById(r2.id()).lastStatus());

        pushNewCommit("d2/z.c");
        tickAt(10000L, r1.id());
        waitRun(r2.id(), 10000L);
        assertEquals("ok", autoRefresh.findById(r1.id()).lastStatus(), "row 1 must refresh for the new commit");
        assertEquals("ok", autoRefresh.findById(r2.id()).lastStatus(), "row 2 must refresh for the new commit");
        String head = autoRefresh.findById(r1.id()).lastRevision();
        assertNotNull(head);
        assertEquals(head, autoRefresh.findById(r2.id()).lastRevision());

        tickAt(20000L, r1.id());
        waitRun(r2.id(), 20000L);
        assertEquals("ok (unchanged)", autoRefresh.findById(r1.id()).lastStatus());
        assertEquals("ok (unchanged)", autoRefresh.findById(r2.id()).lastStatus());
    }

    @Test
    void failedRefresh_doesNotAdvanceRowRevision() throws Exception {
        Files.createDirectories(pusher.resolve("sub"));
        Files.writeString(pusher.resolve("sub/s.c"), "int s(void) { return 1; }\n");
        commitAll(pusher, "sub");
        git(pusher, "push", "origin", "HEAD:main");
        git(clone, "pull", "--ff-only");
        long sid = addSource("fail");
        AutoRefresh.Entry row = autoRefresh.add(sid, "sub", 60, "git");
        tickAt(5000L, row.id());
        String good = autoRefresh.findById(row.id()).lastRevision();
        assertNotNull(good);

        // Upstream moves on, but the row's folder vanishes locally (and upstream) -> folder_missing.
        git(pusher, "rm", "-r", "-q", "sub");
        commitAll(pusher, "rm sub");
        git(pusher, "push", "origin", "HEAD:main");
        tickAt(10000L, row.id());
        AutoRefresh.Entry after = autoRefresh.findById(row.id());
        assertEquals("folder_missing", after.lastStatus());
        assertEquals(good, after.lastRevision(), "failed run must not advance last_revision");

        // The next tick must try again rather than report "unchanged".
        tickAt(20000L, row.id());
        assertEquals("folder_missing", autoRefresh.findById(row.id()).lastStatus());
    }

    @Test
    void scopedRow_recordsHeadAndFolderChangeResetsIt() throws Exception {
        Files.createDirectories(pusher.resolve("sub"));
        Files.writeString(pusher.resolve("sub/s.c"), "int s(void) { return 1; }\n");
        commitAll(pusher, "sub");
        git(pusher, "push", "origin", "HEAD:main");
        git(clone, "pull", "--ff-only");
        long sid = addSource("scoped");
        AutoRefresh.Entry row = autoRefresh.add(sid, "sub", 60, "git");
        tickAt(5000L, row.id());
        assertEquals("ok", autoRefresh.findById(row.id()).lastStatus());
        assertNotNull(autoRefresh.findById(row.id()).lastRevision());

        // interval/enabled changes keep the revision
        autoRefresh.update(row.id(), 120, false, null, null, false, null);
        assertNotNull(autoRefresh.findById(row.id()).lastRevision());
        // same folder value keeps it too
        autoRefresh.update(row.id(), null, true, "./sub/", null, false, null);
        assertNotNull(autoRefresh.findById(row.id()).lastRevision());
        // changing the folder resets it
        autoRefresh.update(row.id(), null, true, null, null, false, null);
        assertNull(autoRefresh.findById(row.id()).lastRevision());

        // update_type change resets it as well
        assertTrue(autoRefresh.setLastRevision(row.id(), "abc1234567"));
        autoRefresh.update(row.id(), null, false, null, null, true, "");
        assertNull(autoRefresh.findById(row.id()).lastRevision());
    }
}
