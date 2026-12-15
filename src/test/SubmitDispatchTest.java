// @file_purpose Tests for ticket 1974: LynxIndexCLI.submit runs any command through the RequestScheduler with captured, streamed output, queue position, cancel and per-request exit code; MCP and auto-refresh as scheduler requests
// @keywords submit submitStructured runStructured submitTask SubmitOptions lineListener exitCode queuePosition Origin.MCP Origin.AUTO Origin.PROMPT exclusive lane read lane non-interactive unchanged
import lynxindex.*;
import lynxindex.commands.Command;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class SubmitDispatchTest {

    private static final long T = 10_000;

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;
    private ByteArrayOutputStream baos;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        // ticket 3100: set_summary is disabled in the def; registered directly (used as an exclusive command below)
        cli.getCommandRegistry().register(new lynxindex.commands.SetSummaryCommand(), CommandLane.EXCLUSIVE);
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable: no Meili work
        baos = new ByteArrayOutputStream();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos, true, StandardCharsets.UTF_8), false));
        cli.setStrictNonInteractive(true);
    }

    @AfterEach
    void tearDown() {
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    // ---------------------------------------------------------------------
    // test commands
    // ---------------------------------------------------------------------

    /** Prints {@code n} numbered lines. */
    private static final class CountCommand extends Command {
        CountCommand() { super("count_lines_test", "prints numbered lines"); }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            String[] p = arg.trim().split("\\s+");
            String tag = p[0];
            int n = Integer.parseInt(p[1]);
            for (int i = 0; i < n; i++) {
                cli.getConsole().println(tag + "-" + i);
                if (i % 10 == 0) Thread.yield();
            }
        }
    }

    private static final class ExitCodeCommand extends Command {
        ExitCodeCommand() { super("exit_code_test", "sets an exit code"); }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            cli.getConsole().println("setting " + arg.trim());
            cli.setExitCode(Integer.parseInt(arg.trim()));
        }
    }

    private static final class ThrowingCommand extends Command {
        ThrowingCommand() { super("throwing_test", "throws"); }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            throw new IllegalStateException("boom");
        }
    }

    /** Cancellable: polls the request's token until cancelled. */
    private static final class PollingCommand extends Command {
        final CountDownLatch entered = new CountDownLatch(1);

        PollingCommand() { super("polling_test", "polls its cancel token"); }

        @Override public boolean isChunked() { return true; }
        @Override public boolean isCancellable() { return true; }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            entered.countDown();
            long deadline = System.currentTimeMillis() + T;
            while (System.currentTimeMillis() < deadline) {
                CancelToken.current().throwIfCancelled("between two test units");
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            cli.getConsole().println("never cancelled");
        }
    }

    private static Set<Thread> schedulerThreads() {
        Set<Thread> out = new HashSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().startsWith(RequestScheduler.THREAD_PREFIX)) out.add(t);
        }
        return out;
    }

    // ---------------------------------------------------------------------
    // read + exclusive mix
    // ---------------------------------------------------------------------

    @Test
    void submit_readAndExclusiveMix_readsPassAndExclusivesRunInSubmitOrder() throws Exception {
        List<String> log = Collections.synchronizedList(new ArrayList<>());
        BlockingCommand first = new BlockingCommand("block_one_test").chunked().log(log).timeout(T);
        BlockingCommand second = new BlockingCommand("block_two_test").chunked().log(log).timeout(T);
        cli.getCommandRegistry().register(first, CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(second, CommandLane.EXCLUSIVE);
        RequestScheduler rs = cli.getRequestScheduler();

        RequestScheduler.Request a = cli.submit(RequestScheduler.Origin.PROMPT, "block_one_test");
        assertTrue(first.entered.await(T, TimeUnit.MILLISECONDS));
        RequestScheduler.Request b = cli.submit(RequestScheduler.Origin.PROMPT, "block_two_test");
        assertEquals(CommandLane.EXCLUSIVE, a.lane());
        assertEquals(CommandLane.EXCLUSIVE, b.lane());
        assertEquals(0, rs.queuePosition(a.id()), "running");
        assertEquals(1, rs.queuePosition(b.id()), "second exclusive waits with a visible position");

        // Reads are not queued behind the exclusive lane.
        RequestScheduler.Request v = cli.submit(RequestScheduler.Origin.PROMPT, "version");
        RequestScheduler.Request ls = cli.submit(RequestScheduler.Origin.PROMPT, "list_sources");
        assertEquals(CommandLane.READ, v.lane());
        assertTrue(v.await(T) && ls.await(T), "reads finish while an exclusive command runs");
        assertEquals(RequestScheduler.State.DONE, v.state());
        assertTrue(v.output().text().contains(LynxIndexCLI.VERSION), v.output().text());
        assertEquals(RequestScheduler.State.RUNNING, a.state());
        assertEquals(RequestScheduler.State.QUEUED, b.state());

        first.release.countDown();
        assertTrue(second.entered.await(T, TimeUnit.MILLISECONDS));
        second.release.countDown();
        assertTrue(a.await(T) && b.await(T));
        assertEquals(List.of("block_one_test:start", "block_one_test:end",
            "block_two_test:start", "block_two_test:end"), log, "exclusive requests run strictly one after the other");
        assertEquals(List.of("block_one_test done"), a.output().lines());
        assertEquals(List.of("block_two_test done"), b.output().lines());
        assertEquals(0, a.exitCode());
        assertNotNull(a.startedAt());
        assertNotNull(a.finishedAt());
        assertEquals("", baos.toString(StandardCharsets.UTF_8), "nothing reached the base console");
    }

    // ---------------------------------------------------------------------
    // output: captured, streamed, ordered per request
    // ---------------------------------------------------------------------

    @Test
    void submit_streamsOutputLinesInOrderPerRequest() throws Exception {
        cli.getCommandRegistry().register(new CountCommand(), CommandLane.READ);
        // One command object runs once at a time (its parsed args), so the concurrent
        // requests are other commands.
        int n = 300;
        List<String> streamed = Collections.synchronizedList(new ArrayList<>());
        LynxIndexCLI.SubmitOptions o = new LynxIndexCLI.SubmitOptions();
        o.lineListener = streamed::add;
        o.width = () -> 80;
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "count_lines_test a " + n, o);
        List<RequestScheduler.Request> others = new ArrayList<>();
        for (int i = 0; i < 8; i++) others.add(cli.submit(RequestScheduler.Origin.MCP, "version"));
        assertTrue(r.await(T));
        for (RequestScheduler.Request x : others) {
            assertTrue(x.await(T));
            assertFalse(x.output().text().contains("a-"), "no lines of another request leaked in");
        }
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < n; i++) expected.add("a-" + i);
        assertEquals(expected, r.output().lines());
        assertEquals(expected, streamed, "the listener saw every line, in order, as produced");
    }

    // ---------------------------------------------------------------------
    // exit code and failures
    // ---------------------------------------------------------------------

    @Test
    void submit_exitCodeBelongsToTheRequest_notTheProcess() throws Exception {
        cli.getCommandRegistry().register(new ExitCodeCommand(), CommandLane.READ);
        cli.setExitCode(0);
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "exit_code_test 3");
        assertTrue(r.await(T));
        assertEquals(RequestScheduler.State.DONE, r.state());
        assertEquals(3, r.exitCode());
        assertEquals(0, cli.getExitCode(), "a submitted command does not change the CLI exit code");
    }

    @Test
    void submit_unknownCommand_printsErrorWithExitCode1() throws Exception {
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "no_such_command_xyz --a b");
        assertEquals(CommandLane.READ, r.lane());
        assertTrue(r.await(T));
        assertEquals(RequestScheduler.State.DONE, r.state());
        assertEquals(1, r.exitCode());
        assertTrue(r.output().text().contains("Unknown command: no_such_command_xyz"), r.output().text());
    }

    @Test
    void submit_throwingCommand_endsFailedWithErrorLine() throws Exception {
        cli.getCommandRegistry().register(new ThrowingCommand(), CommandLane.READ);
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "throwing_test");
        assertTrue(r.await(T));
        assertEquals(RequestScheduler.State.FAILED, r.state());
        assertEquals(1, r.exitCode());
        assertTrue(r.output().text().contains("Error: boom"), r.output().text());
        // The read side was released: an exclusive command still gets the DB afterwards.
        RequestScheduler.Request after = cli.submit(RequestScheduler.Origin.PROMPT, "set_summary nothing/here --text x");
        assertTrue(after.await(T), "no gate left held by the failed read");
    }

    @Test
    void submit_emptyLine_isRejected() {
        assertThrows(IllegalArgumentException.class, () -> cli.submit(RequestScheduler.Origin.PROMPT, "  "));
    }

    // ---------------------------------------------------------------------
    // cancel
    // ---------------------------------------------------------------------

    @Test
    void submit_cancelRunningCancellableCommand_endsCancelled() throws Exception {
        PollingCommand cmd = new PollingCommand();
        cli.getCommandRegistry().register(cmd, CommandLane.EXCLUSIVE);
        RequestScheduler rs = cli.getRequestScheduler();
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "polling_test");
        assertTrue(cmd.entered.await(T, TimeUnit.MILLISECONDS));
        RequestScheduler.Request queued = cli.submit(RequestScheduler.Origin.PROMPT, "polling_test");
        assertEquals(1, rs.queuePosition(queued.id()));
        assertTrue(rs.cancel(queued.id()), "a queued request is removed");
        assertTrue(rs.cancel(r.id()));
        assertTrue(r.await(T) && queued.await(T));
        assertEquals(RequestScheduler.State.CANCELLED, r.state());
        assertEquals(RequestScheduler.State.CANCELLED, queued.state());
        assertNull(queued.startedAt(), "removed before it started");
        assertEquals(1, r.output().lines().size(), r.output().text());
        assertTrue(r.output().text().contains("Cancelled: polling_test - between two test units"), r.output().text());
        assertEquals(1, queued.output().lines().size());
        assertTrue(queued.output().text().startsWith("Cancelled: polling_test"), queued.output().text());
    }

    // ---------------------------------------------------------------------
    // origins: priority in the exclusive lane, MCP, AUTO
    // ---------------------------------------------------------------------

    @Test
    void exclusiveLane_promptRunsAheadOfQueuedAutoRefresh() throws Exception {
        Path src = tempDir.resolve("src");
        Files.createDirectories(src);
        Files.writeString(src.resolve("a.c"), "int a = 1;\n");
        RequestScheduler.Request add = cli.submit(RequestScheduler.Origin.PROMPT,
            "add_source " + src + " --source alpha");
        assertTrue(add.await(T));
        assertEquals(0, add.exitCode(), add.output().text());
        long sourceId = new Projects(Database.getConnection()).findByName("alpha").id();
        AutoRefresh.Entry row = new AutoRefresh(Database.getConnection(), () -> 0L, java.time.ZoneOffset.UTC).add(sourceId, null, 60);

        List<String> log = Collections.synchronizedList(new ArrayList<>());
        BlockingCommand blocker = new BlockingCommand("block_one_test").chunked().log(log).timeout(T);
        cli.getCommandRegistry().register(blocker, CommandLane.EXCLUSIVE);
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        RequestScheduler rs = cli.getRequestScheduler();
        rs.addListener((r, from, to) -> {
            if (to == RequestScheduler.State.RUNNING && !r.commandLine().startsWith("add_source")) {
                order.add(r.origin() + ":" + r.commandLine());
            }
        });

        RequestScheduler.Request block = cli.submit(RequestScheduler.Origin.PROMPT, "block_one_test");
        assertTrue(blocker.entered.await(T, TimeUnit.MILLISECONDS));
        AutoRefreshScheduler timer = new AutoRefreshScheduler(cli, 3_600_000L, () -> 10_000L);
        assertEquals(List.of(row.id()), timer.tick());
        RequestScheduler.Request prompt = cli.submit(RequestScheduler.Origin.PROMPT, "refresh --source alpha");

        List<RequestScheduler.Request> queued = rs.queued(CommandLane.EXCLUSIVE);
        assertEquals(2, queued.size());
        assertSame(prompt, queued.get(0), "PROMPT is dequeued before the earlier AUTO request");
        RequestScheduler.Request auto = queued.get(1);
        assertEquals(RequestScheduler.Origin.AUTO, auto.origin());
        assertEquals(CommandLane.EXCLUSIVE, auto.lane());
        assertEquals(2, rs.queuePosition(auto.id()));

        blocker.release.countDown();
        assertTrue(block.await(T) && prompt.await(T) && auto.await(T));
        assertEquals(RequestScheduler.State.DONE, prompt.state(), prompt.output().text());
        assertEquals(RequestScheduler.State.DONE, auto.state());
        TestWait.waitUntil("3 requests recorded", () -> order.size() >= 3);
        assertEquals(3, order.size(), order.toString());
        assertTrue(order.get(1).startsWith("PROMPT:refresh"), order.toString());
        assertTrue(order.get(2).startsWith("AUTO:"), order.toString());
        assertEquals("ok", new AutoRefresh(Database.getConnection()).findById(row.id()).lastStatus());
        assertFalse(timer.isInFlight(row.id()));
    }

    @Test
    void mcpToolCall_isASchedulerRequestWithOriginMcp() throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        cli.getRequestScheduler().addListener((r, from, to) -> {
            if (to.isFinished()) seen.add(r.origin() + " " + r.lane() + " " + r.commandLine() + " " + to);
        });
        McpProtocolHandler mcp = new McpProtocolHandler(cli);
        String resp = mcp.processMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\","
            + "\"params\":{\"name\":\"version\",\"arguments\":{}}}");
        assertTrue(resp.contains(LynxIndexCLI.VERSION), resp);
        TestWait.waitUntil("the MCP request finished", () -> !seen.isEmpty());
        assertEquals(List.of("MCP READ version DONE"), seen);
        assertEquals("", baos.toString(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------------
    // non-interactive CLI unchanged
    // ---------------------------------------------------------------------

    @Test
    void nonInteractiveRun_unchanged_andStartsNoScheduler() throws Exception {
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "version");
        assertTrue(r.await(T));
        String submitted = r.output().text().trim();

        LynxIndexCLI fresh = new LynxIndexCLI();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Set<Thread> before = schedulerThreads();
        try {
            fresh.initializeArgs(new String[] {"version"});
            fresh.initialize(); // reuses the open database
            fresh.setConsole(new ConsoleOutput(new PrintStream(out, true, StandardCharsets.UTF_8), false));
            fresh.runNonInteractive();
            Set<Thread> after = schedulerThreads();
            after.removeAll(before);
            assertTrue(after.isEmpty(), "a one-shot run starts no scheduler threads: " + after);
            assertEquals(0, fresh.getExitCode());
        } finally {
            fresh.close(); // also closes the shared database; tearDown copes
        }
        String direct = out.toString(StandardCharsets.UTF_8).trim();
        assertTrue(direct.contains(LynxIndexCLI.VERSION), direct);
        assertEquals(direct, submitted, "same output through submit as through the non-interactive run");
    }
}
