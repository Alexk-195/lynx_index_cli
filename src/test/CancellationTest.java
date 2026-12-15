// @file_purpose Tests ticket 1973: cooperative cancellation of refresh, verify and grep through RequestScheduler, queued-request cancel, shielded uncancellable commands
// @keywords CancelToken CancelledException cancel refresh mid-run consistency verify clean grep large tree queued request CANCELLED output line shield isCancellable OrderedParallelScan
import lynxindex.*;
import lynxindex.SchedulerBase.Origin;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.State;
import lynxindex.commands.Command;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Ticket 1973 end to end: requests run on a {@link RequestScheduler} whose work dispatches the
 * command line like the TUI does ({@code dispatchCaptured}); cancel goes through
 * {@link RequestScheduler#cancel}. Points where a command is mid-run are made deterministic by
 * holding the DB gate in the test thread.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class CancellationTest {

    @TempDir
    Path tempDir;

    private Path corpus;
    private LynxIndexCLI cli;
    private RequestScheduler scheduler;

    @BeforeEach
    void setUp() throws Exception {
        corpus = tempDir.resolve("corpus");
        Files.createDirectories(corpus);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable unless a test opts in
        cli.setConsole(new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true,
            StandardCharsets.UTF_8), false));
        cli.setStrictNonInteractive(true);
        scheduler = new RequestScheduler();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("lynx.grep.progress_ms");
        scheduler.close();
        cli.close();
        if (Database.isInitialized()) Database.close();
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    private static String content(int file, int lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            sb.append("int file_").append(file).append("_line_").append(i)
              .append(" = 1; // padding padding padding\n");
        }
        return sb.toString();
    }

    private void makeCorpus(int files, int lines) throws Exception {
        for (int i = 0; i < files; i++) {
            Path dir = corpus.resolve("d" + (i % 20));
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("file_" + i + ".c"), content(i, lines));
        }
    }

    /** Submits {@code line} as a request whose work dispatches it into the request's own output. */
    private Request submit(Origin origin, String line) {
        String hotword = line.split("\\s+", 2)[0];
        CommandLane lane = cli.getCommandRegistry().laneOf(hotword);
        return scheduler.submit(origin, line, lane, new CapturedOutput(),
            r -> cli.dispatchCaptured(r.commandLine(), r.output(), 300));
    }

    private String run(String line) {
        CapturedOutput sink = new CapturedOutput();
        assertTrue(cli.dispatchCaptured(line, sink, 300), "known command: " + line);
        return sink.text();
    }

    private static void waitUntil(String what, BooleanSupplier cond) throws InterruptedException {
        TestWait.waitUntil(what, cond, 30, 1);
    }

    private static long scalar(String sql) throws SQLException {
        return Database.read(() -> {
            try (Statement st = Database.getConnection().createStatement();
                 ResultSet rs = st.executeQuery(sql)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    private static long fileCount() throws SQLException {
        return scalar("SELECT COUNT(*) FROM nodes WHERE type_id = " + Nodes.TYPE_FILE);
    }

    /** FKs, integrity and FTS agree; every indexed file has exactly the chunks its disk content needs. */
    private void assertConsistent(String source) throws SQLException {
        Database.read(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                try (ResultSet rs = st.executeQuery("PRAGMA foreign_key_check")) {
                    assertFalse(rs.next(), "foreign key violation");
                }
                try (ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
                    rs.next();
                    assertEquals("ok", rs.getString(1));
                }
                try (ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*) FROM nodes n WHERE n.type_id = " + Nodes.TYPE_FILE
                        + " AND n.id NOT IN (SELECT rowid FROM nodes_fts)")) {
                    rs.next();
                    assertEquals(0, rs.getLong(1), "file node without nodes_fts row");
                }
            }
            Projects.Entry p = new Projects(Database.getConnection()).findByName(source);
            assertNotNull(p, "source exists");
            Chunks chunks = new Chunks(Database.getConnection());
            Chunker chunker = new Chunker();
            for (Nodes.Entry n : new Nodes(Database.getConnection()).listFilesByProject(p.id())) {
                String rel = n.path().substring(source.length() + 1);
                String disk;
                try {
                    disk = Files.readString(corpus.resolve(rel));
                } catch (java.io.IOException e) {
                    throw new SQLException(e);
                }
                assertEquals(chunker.chunk(disk).size(), chunks.listByNode(n.id()).size(),
                    "chunks of " + n.path() + " are complete");
                assertEquals(Nodes.STATE_INDEXED, n.stateId(), n.path() + " fully indexed");
            }
            return null;
        });
    }

    /**
     * Starts {@code line} (a refresh) and cancels it deterministically mid-run: once it has
     * written a few chunks, a reader in this thread blocks its next write chunk, the cancel is
     * issued, and the reader lets the chunk through. The refresh must stop at the next boundary.
     */
    private Request cancelRefreshMidRun(String line) throws Exception {
        long chunks0 = Database.gate().snapshot().writeChunks();
        Request r = submit(Origin.PROMPT, line);
        waitUntil("refresh writing", () -> Database.gate().snapshot().writeChunks() >= chunks0 + 10
            || r.state().isFinished());
        Database.acquireRead();
        try {
            waitUntil("refresh chunk waiting for the reader",
                () -> Database.gate().snapshot().waitingWriters() == 1 || r.state().isFinished());
            assertEquals(State.RUNNING, r.state(), "refresh still running when cancelled");
            assertTrue(scheduler.cancel(r.id()));
        } finally {
            Database.releaseRead();
        }
        assertTrue(r.await(30_000), "cancelled refresh stopped in bounded time");
        return r;
    }

    // ---------------------------------------------------------------------
    // refresh
    // ---------------------------------------------------------------------

    @Test
    void refreshCancelledMidRun_endsCancelled_dbConsistent_nextRefreshCompletes() throws Exception {
        makeCorpus(300, 30);
        Request r = cancelRefreshMidRun("refresh --dir " + corpus + " --source alpha");

        assertEquals(State.CANCELLED, r.state(), r.output().text());
        String out = r.output().text();
        assertTrue(out.contains("Cancelled: refresh - 'alpha' stopped after"), out);
        assertFalse(out.contains("Refresh complete"), out);
        long done = fileCount();
        assertTrue(done > 0 && done < 300, "stopped part way: " + done + " file(s)");
        assertConsistent("alpha");

        String again = run("refresh --source alpha");
        assertTrue(again.contains("Refresh complete"), again);
        assertEquals(300, fileCount());
        assertConsistent("alpha");
    }

    /** With a live Meilisearch: after a cancelled refresh, verify reports the source in sync. */
    @Test
    void refreshCancelledMidRun_withMeilisearch_verifyIsCleanAfterwards() throws Exception {
        LynxIndexConfiguration fresh = LynxIndexConfiguration.loadOrDefault(null, null);
        cli.getConfig().meili_host = TestMeili.url();
        TestMeili.assumeAvailable(
            MeiliClient.fromConfig(cli.getConfig()).canAuthenticate(),
            "Meilisearch not available");
        String src = "cancel1973_" + System.nanoTime();
        makeCorpus(300, 30);
        try {
            Request r = cancelRefreshMidRun("refresh --dir " + corpus + " --source " + src);
            assertEquals(State.CANCELLED, r.state(), r.output().text());
            assertConsistent(src);

            String verify = run("verify --source " + src);
            assertTrue(verify.contains("Result: OK"), "Meilisearch matches SQLite after the cancel:\n" + verify);

            assertTrue(run("refresh --source " + src).contains("Refresh complete"));
            assertEquals(300, fileCount());
            assertTrue(run("verify --source " + src).contains("Result: OK"));
        } finally {
            run("remove_source " + src);
        }
    }

    /** A cancelled verify stops before its comparison and ends CANCELLED (it changed nothing). */
    @Test
    void verifyCancelledWhileRunning_endsCancelled() throws Exception {
        LynxIndexConfiguration fresh = LynxIndexConfiguration.loadOrDefault(null, null);
        cli.getConfig().meili_host = TestMeili.url();
        TestMeili.assumeAvailable(
            MeiliClient.fromConfig(cli.getConfig()).isReachable(),
            "Meilisearch not available");
        makeCorpus(5, 5);
        cli.getConfig().meili_host = "http://127.0.0.1:1";
        run("add_source " + corpus + " --source vsrc");
        cli.getConfig().meili_host = TestMeili.url();

        // Hold a write chunk: verify's first SQLite read waits for it, then the cancel lands.
        Database.acquireWrite();
        Request r;
        try {
            r = submit(Origin.PROMPT, "index_verify --source vsrc");
            waitUntil("verify waiting for its read unit", () -> Database.gate().snapshot().waitingReaders() == 1);
            assertTrue(scheduler.cancel(r.id()));
        } finally {
            Database.releaseWrite();
        }
        assertTrue(r.await(30_000));
        assertEquals(State.CANCELLED, r.state(), r.output().text());
        String out = r.output().text();
        assertTrue(out.contains("Cancelled: index_verify - stopped before the comparison finished"), out);
        assertFalse(out.contains("Result:"), out);
    }

    // ---------------------------------------------------------------------
    // grep
    // ---------------------------------------------------------------------

    @Test
    void grepCancelledOnLargeTree_stopsEarly_endsCancelled() throws Exception {
        int files = 3000;
        makeCorpus(files, 10);
        run("add_source " + corpus + " --source big");
        assertEquals(files, fileCount());

        System.setProperty("lynx.grep.progress_ms", "0"); // a progress callback after every file
        AtomicReference<Request> ref = new AtomicReference<>();
        CapturedOutput sink = new CapturedOutput();
        sink.setStatusListener(msg -> {
            // First progress line: the scan is running. Cancel it through the scheduler.
            while (ref.get() == null) Thread.onSpinWait();
            scheduler.cancel(ref.get().id());
        });
        Request r = scheduler.submit(Origin.MCP, "search_regex padding --source big --count true",
            CommandLane.READ, sink, req -> cli.dispatchCaptured(req.commandLine(), req.output(), 300));
        ref.set(r);
        assertTrue(r.await(30_000), "cancelled grep stopped in bounded time");
        assertEquals(State.CANCELLED, r.state(), sink.text());
        Matcher m = Pattern.compile("Cancelled: search_regex - stopped after (\\d+) file\\(s\\) scanned").matcher(sink.text());
        assertTrue(m.find(), sink.text());
        long scanned = Long.parseLong(m.group(1));
        assertTrue(scanned < files / 2, "grep stopped early, after " + scanned + " of " + files + " files");
        assertFalse(sink.text().contains("SOURCE"), "no result table after a cancel:\n" + sink.text());
        waitUntil("grep workers gone", () -> Thread.getAllStackTraces().keySet().stream()
            .noneMatch(t -> t.isAlive() && t.getName().equals("grep-scan")));
    }

    /** The ordered scan notices a cancel while a worker is still busy, within a bounded time. */
    @Test
    void orderedParallelScan_cancelWhileWorkerBusy_throwsPromptly() throws Exception {
        CancelToken token = new CancelToken();
        CountDownLatch busy = new CountDownLatch(1);
        Iterator<Integer> endless = new Iterator<>() {
            int i;
            @Override public boolean hasNext() { return true; }
            @Override public Integer next() { return i++; }
        };
        Thread canceller = new Thread(() -> {
            try {
                busy.await();
                Thread.sleep(50);
            } catch (InterruptedException ignored) { }
            token.cancel();
        });
        canceller.start();
        long t0 = System.nanoTime();
        try (CancelToken.Scope s = CancelToken.bind(token)) {
            assertThrows(CancelledException.class, () -> OrderedParallelScan.<Integer, Integer>run(
                endless, 2, "cancel-scan-test", i -> {
                    busy.countDown();
                    try {
                        Thread.sleep(60_000); // a "huge file"
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return i;
                }, x -> true));
        }
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertTrue(ms < 5_000, "stopped within a bounded time: " + ms + " ms");
        canceller.join();
    }

    // ---------------------------------------------------------------------
    // queued request, shielded commands
    // ---------------------------------------------------------------------

    @Test
    void queuedRequestCancelled_neverRuns_endsCancelledWithOutputLine() throws Exception {
        makeCorpus(5, 5);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Request blocker = scheduler.submit(Origin.PROMPT, "blocker", CommandLane.EXCLUSIVE, null, r -> {
            started.countDown();
            assertTrue(release.await(30, TimeUnit.SECONDS));
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        Request queued = submit(Origin.PROMPT, "refresh --dir " + corpus + " --source never");
        assertEquals(1, scheduler.queuePosition(queued.id()));
        assertTrue(scheduler.cancel(queued.id()));
        assertTrue(queued.await(5_000));
        assertEquals(State.CANCELLED, queued.state());
        assertNull(queued.startedAt(), "never started");
        assertTrue(queued.output().text().contains("Cancelled: refresh - removed from the queue before it started"),
            queued.output().text());
        release.countDown();
        assertTrue(blocker.await(10_000));
        assertEquals(State.DONE, blocker.state());
        assertEquals(0, scalar("SELECT COUNT(*) FROM projects WHERE name = 'never'"), "the queued refresh never ran");
    }

    /** Probe command recording the cancel token it sees and blocking until released. */
    private static final class Probe extends Command {
        final boolean cancellable;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile CancelToken seen;

        Probe(String hotword, boolean cancellable) {
            super(hotword, "test probe", "");
            this.cancellable = cancellable;
        }

        @Override public boolean isCancellable() { return cancellable; }
        @Override public boolean isChunked() { return true; }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            seen = CancelToken.current();
            entered.countDown();
            try {
                assertTrue(release.await(30, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            CancelToken.checkCurrent(); // the command's "next chunk boundary"
            cli.getConsole().println("probe finished");
        }
    }

    @Test
    void uncancellableCommand_isShielded_runsToItsEnd() throws Exception {
        Probe probe = new Probe("probe_shielded", false);
        cli.getCommandRegistry().register(probe, CommandLane.EXCLUSIVE);
        Request r = submit(Origin.PROMPT, "probe_shielded");
        assertTrue(probe.entered.await(10, TimeUnit.SECONDS));
        assertSame(CancelToken.NONE, probe.seen, "an uncancellable command never sees the request's token");
        assertTrue(scheduler.cancel(r.id()));
        assertTrue(r.isCancelRequested());
        probe.release.countDown();
        assertTrue(r.await(10_000));
        assertEquals(State.DONE, r.state(), r.output().text());
        assertTrue(r.output().text().contains("probe finished"));
    }

    @Test
    void cancellableCommand_seesRequestToken_andPrintsOneCancelledLine() throws Exception {
        Probe probe = new Probe("probe_cancellable", true);
        cli.getCommandRegistry().register(probe, CommandLane.READ);
        Request r = submit(Origin.MCP, "probe_cancellable");
        assertTrue(probe.entered.await(10, TimeUnit.SECONDS));
        assertSame(r.cancelToken(), probe.seen);
        assertTrue(scheduler.cancel(r.id()));
        probe.release.countDown();
        assertTrue(r.await(10_000));
        assertEquals(State.CANCELLED, r.state());
        String out = r.output().text();
        assertFalse(out.contains("probe finished"), out);
        assertEquals(1, out.split("Cancelled:", -1).length - 1, "exactly one cancelled line:\n" + out);
        assertTrue(out.contains("Cancelled: probe_cancellable - cancelled"), out);
    }

    @Test
    void cancelToken_bindAndShield_restorePreviousBinding() {
        assertSame(CancelToken.NONE, CancelToken.current());
        CancelToken t = new CancelToken();
        try (CancelToken.Scope a = CancelToken.bind(t)) {
            assertSame(t, CancelToken.current());
            try (CancelToken.Scope b = CancelToken.shield()) {
                t.cancel();
                assertSame(CancelToken.NONE, CancelToken.current());
                CancelToken.checkCurrent(); // shielded: no throw
            }
            assertThrows(CancelledException.class, CancelToken::checkCurrent);
        }
        assertSame(CancelToken.NONE, CancelToken.current());
        CancelToken.NONE.cancel();
        assertFalse(CancelToken.NONE.isCancelled(), "NONE can never be cancelled");
    }
}
