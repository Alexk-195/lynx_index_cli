// @file_purpose Tests of the TUI Tasks view and Help view (ticket 1967): both scheduler lanes with origin, queue position, live progress and errors, cancel/remove with confirmation, auto-refresh requests and schedule rows with refresh-now and pause/resume, Help overview keys from the bindings, MCP endpoint without the token, F1 topic, status bar running-task indicator, headless F5/F1 runs
// @keywords TasksHelpViewTest TasksView HelpView McpInfo auth token never shown queued #1 cancel confirm dialog auto-refresh-row progress printStatus schedule paused due auto_refresh_set refresh --source ShellStatus activity running-task indicator ExternalTerminal F5
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.*;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class TasksHelpViewTest {

    private static final long T = 10_000;

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;
    private TasksView tasks;
    private TuiHarness h;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable: no Meili work
        cli.setConsole(new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), false));
        cli.setStrictNonInteractive(true);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
        if (tasks != null) tasks.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private static BlockingCommand blocking(String hotword) {
        return new BlockingCommand(hotword).status("reconciling 42% (21/50 files)")
            .cancellable("between two files").quiet().timeout(T);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(java.util.function.BooleanSupplier c, String what) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < end) {
            if (c.getAsBoolean()) return;
            sleep(5);
        }
        fail("timed out waiting for " + what);
    }

    private static String plain(List<AttributedString> lines) {
        StringBuilder sb = new StringBuilder();
        for (AttributedString l : lines) sb.append(l.toString()).append('\n');
        return sb.toString();
    }

    private static KeyEvent ch(String c) {
        return new KeyEvent(KeyAction.CHAR, c);
    }

    private static SourcesModel.Loader loader(List<SourcesModel.Source> sources) {
        return new SourcesModel.Loader() {
            @Override public List<SourcesModel.Source> sources() { return sources; }
            @Override public long[] counts(SourcesModel.Source s) { return new long[] {-1, -1}; }
            @Override public SourcesModel.MeiliCounts meili() { return new SourcesModel.MeiliCounts(null, "off"); }
        };
    }

    private static SourcesModel.Source source(String name, SourcesModel.Schedule... rows) {
        return new SourcesModel.Source(1, name, "", "/tmp/" + name, null, true, null, List.of(rows), -1, -1, null);
    }

    private TasksView cliTasks(SourcesModel.Loader l) {
        return new TasksView(cli::getRequestScheduler, line -> cli.submit(RequestScheduler.Origin.PROMPT, line), l, () -> true, 60);
    }

    // ================================================================== Tasks view

    @Test
    void bothLanes_queuePosition_progress_removeQueued_cancelRunningAfterConfirm() throws Exception {
        BlockingCommand a = blocking("block_a_test");
        BlockingCommand b = blocking("block_b_test");
        cli.getCommandRegistry().register(a, CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(b, CommandLane.EXCLUSIVE);
        RequestScheduler.Request ra = cli.submit(RequestScheduler.Origin.PROMPT, "block_a_test");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        RequestScheduler.Request rb = cli.submit(RequestScheduler.Origin.PROMPT, "block_b_test");
        RequestScheduler.Request rh = cli.submit(RequestScheduler.Origin.MCP, "help");
        await(() -> rh.state().isFinished(), "help done");

        tasks = cliTasks(null);
        assertEquals(List.of(ra.id(), rb.id(), rh.id()), tasks.requests().stream().map(RequestScheduler.Request::id).toList());
        String s = plain(tasks.render(140, 30));
        assertTrue(s.contains("1 running") && s.contains("1 queued") && s.contains("1 finished"), s);
        assertTrue(s.matches("(?s).*#" + ra.id() + "\\s+PROMPT\\s+excl\\s+. running\\s+block_a_test.*reconciling 42% \\(21/50 files\\).*"), s);
        assertTrue(s.matches("(?s).*#" + rb.id() + "\\s+PROMPT\\s+excl\\s+queued #1\\s+block_b_test.*waiting \\(#1 in the exclusive lane\\).*"), s);
        assertTrue(s.matches("(?s).*#" + rh.id() + "\\s+MCP\\s+read\\s+✔ done\\s+help.*"), s);

        // the queued one is removed at once
        tasks.onKey(KeyEvent.of(KeyAction.DOWN));
        assertEquals(rb.id(), tasks.selected().id());
        tasks.onKey(ch("c"));
        assertEquals(RequestScheduler.State.CANCELLED, rb.state());
        assertNull(tasks.lastDialog());
        assertTrue(tasks.flash().contains("removed #" + rb.id()), tasks.flash());

        // the running one asks first; "n" keeps it running, "y" cancels it
        tasks.onKey(KeyEvent.of(KeyAction.UP));
        assertEquals(ra.id(), tasks.selected().id());
        tasks.onKey(KeyEvent.of(KeyAction.DELETE));
        DialogOverlay d = tasks.lastDialog();
        assertNotNull(d);
        assertTrue(d.isConfirm());
        d.onKey(ch("n"));
        sleep(50);
        assertEquals(RequestScheduler.State.RUNNING, ra.state());
        tasks.onKey(ch("c"));
        tasks.lastDialog().onKey(ch("y"));
        await(() -> ra.state() == RequestScheduler.State.CANCELLED, "cancelled");
        s = plain(tasks.render(140, 30));
        assertTrue(s.matches("(?s).*#" + ra.id() + "\\s+PROMPT\\s+excl\\s+⊘ cancelled.*Cancelled: block_a_test.*"), s);

        // Enter shows the output of the selected request
        tasks.onKey(KeyEvent.of(KeyAction.ENTER));
        assertTrue(tasks.detailsOpen());
        s = plain(tasks.render(140, 30));
        assertTrue(s.contains("block_a_test started"), s);
        tasks.onKey(KeyEvent.of(KeyAction.ESC));
        assertFalse(tasks.detailsOpen());
    }

    @Test
    void failedRequestShowsItsError() throws Exception {
        cli.getCommandRegistry().register(new Command("boom_test", "throws") {
            @Override public void execute(LynxIndexCLI c, String arg) { throw new IllegalStateException("disk on fire"); }
        }, CommandLane.READ);
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "boom_test");
        await(() -> r.state().isFinished(), "failed");
        tasks = cliTasks(null);
        String s = plain(tasks.render(120, 20));
        assertTrue(s.contains("✘ failed") && s.contains("disk on fire") && s.contains("1 failed"), s);
    }

    @Test
    void autoRefreshRequest_showsRowSourceAndProgress_andCanBeCancelled() throws Exception {
        SourcesModel.Schedule row = new SourcesModel.Schedule(7, null, 3600, true, null, null, null,
            "reconciling 42% (1234/2900 files)", System.currentTimeMillis() / 1000);
        tasks = cliTasks(loader(List.of(source("alpha", row))));
        tasks.reload();
        await(() -> !tasks.schedule().isEmpty() && !tasks.isLoading(), "schedule");
        CountDownLatch entered = new CountDownLatch(1);
        RequestScheduler.Request r = cli.submitTask(RequestScheduler.Origin.AUTO, "auto-refresh-row-7", CommandLane.EXCLUSIVE, req -> {
            entered.countDown();
            long end = System.currentTimeMillis() + T;
            while (System.currentTimeMillis() < end) {
                CancelToken.current().throwIfCancelled("auto-refresh stopped between two units");
                sleep(2);
            }
        });
        assertTrue(entered.await(T, TimeUnit.MILLISECONDS));
        String s = plain(tasks.render(160, 30));
        assertTrue(s.matches("(?s).*#" + r.id() + "\\s+AUTO\\s+excl\\s+. running\\s+auto-refresh row 7 \\(alpha\\).*reconciling 42% \\(1234/2900 files\\).*"), s);
        assertTrue(s.contains("active: AUTO 1"), s);
        tasks.onKey(ch("c"));
        tasks.lastDialog().onKey(ch("y"));
        await(() -> r.state() == RequestScheduler.State.CANCELLED, "auto-refresh cancelled");
    }

    @Test
    void scheduleRows_nextRun_paused_refreshNowAndPauseResume() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        SourcesModel.Schedule due = new SourcesModel.Schedule(1, null, 3600, true, "git", null, null, null, null);
        SourcesModel.Schedule later = new SourcesModel.Schedule(2, "docs", 7200, true, null, now - 600, "ok (unchanged)", null, null);
        SourcesModel.Schedule paused = new SourcesModel.Schedule(3, null, 600, false, null, now - 60, "error: gone", null, null);
        List<String> submitted = new ArrayList<>();
        RequestScheduler sched = new RequestScheduler();
        try {
            tasks = new TasksView(() -> sched, line -> {
                submitted.add(line);
                return sched.submit(RequestScheduler.Origin.PROMPT, line, CommandLane.READ, null, req -> { });
            }, loader(List.of(source("alpha", due, later), source("my repo", paused))), () -> false, 60);
            tasks.onActivate();
            await(() -> tasks.schedule().size() == 3, "schedule");
            String s = plain(tasks.render(140, 30));
            assertTrue(s.contains("Auto-refresh") && s.contains("scheduler off in this process") && s.contains("3 rows"), s);
            assertTrue(s.matches("(?s).*1\\s+alpha\\s+\\(root\\)\\s+1h\\+git\\s+never\\s+due\\s+-.*"), s);
            assertTrue(s.matches("(?s).*2\\s+alpha\\s+docs\\s+2h\\s+10m ago\\s+in 1h50m\\s+ok \\(unchanged\\).*"), s);
            assertTrue(s.matches("(?s).*3\\s+my repo\\s+\\(root\\)\\s+10m\\s+1m ago\\s+paused\\s+error: gone.*"), s);

            tasks.onKey(KeyEvent.of(KeyAction.TAB));
            assertTrue(tasks.scheduleFocused());
            tasks.onKey(ch("r"));
            assertEquals("refresh --source alpha", submitted.get(0));
            tasks.onKey(KeyEvent.of(KeyAction.DOWN));
            tasks.onKey(KeyEvent.of(KeyAction.DOWN));
            tasks.onKey(ch("r"));
            assertEquals("refresh --source \"my repo\"", submitted.get(1));
            tasks.onKey(ch("p"));
            assertEquals("auto_refresh_set --id 3 --enabled true", submitted.get(2));
            tasks.onKey(KeyEvent.of(KeyAction.UP));
            tasks.onKey(ch("p"));
            assertEquals("auto_refresh_set --id 2 --enabled false", submitted.get(3));
            // "c" does nothing on the schedule
            tasks.onKey(ch("c"));
            assertEquals(4, submitted.size());
            s = plain(tasks.render(140, 30));
            assertTrue(s.contains("refresh --source alpha"), "the action's request is listed: " + s);
        } finally {
            sched.close();
        }
    }

    @Test
    void scheduleRows_cronRow_showsScheduleColumnAndNextRunFromNextRunAt() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        SourcesModel.Schedule cronRow = new SourcesModel.Schedule(4, "docs", null, "0 1/6 * * *", now + 7230, true, "git", null, null, null, null);
        tasks = new TasksView(() -> new RequestScheduler(), line -> null, loader(List.of(source("alpha", cronRow))), () -> false, 60);
        tasks.onActivate();
        await(() -> tasks.schedule().size() == 1, "schedule");
        String s = plain(tasks.render(140, 30));
        assertTrue(s.contains("SCHEDULE"), s);
        assertTrue(s.matches("(?s).*4\\s+alpha\\s+docs\\s+cron 0 1/6 \\* \\* \\*\\+git\\s+never\\s+in 2h.*"), s);
    }

    @Test
    void realRefreshFromTheSchedule_isListedAsPromptRequest() throws Exception {
        Path dir = tempDir.resolve("repo");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Files.writeString(dir.resolve("a.c"), "int main(void) { return 0; }\n");
        RequestScheduler.Request add = cli.submit(RequestScheduler.Origin.PROMPT, "add_source " + dir + " --source tasks_src");
        add.await(T);
        assertEquals(RequestScheduler.State.DONE, add.state());
        RequestScheduler.Request ar = cli.submit(RequestScheduler.Origin.PROMPT, "auto_refresh_add --source tasks_src --interval 3600");
        ar.await(T);
        tasks = cliTasks(new SourcesModel.DbLoader(cli.getConfig()));
        tasks.onActivate();
        await(() -> tasks.schedule().size() == 1, "schedule from the DB");
        tasks.onKey(KeyEvent.of(KeyAction.TAB));
        tasks.onKey(ch("r"));
        RequestScheduler.Request r = tasks.selected();
        assertEquals("refresh --source tasks_src", r.commandLine());
        assertEquals(RequestScheduler.Origin.PROMPT, r.origin());
        r.await(T);
        assertTrue(r.state().isFinished());
        String s = plain(tasks.render(160, 30));
        assertTrue(s.contains("refresh --source tasks_src") && s.contains("tasks_src"), s);
    }

    @Test
    void noScheduler_andNarrowWidthFits() {
        tasks = new TasksView(null, null, null, null, 0);
        String s = plain(tasks.render(80, 20));
        assertTrue(s.contains("No request scheduler"), s);
        tasks = cliTasks(loader(List.of()));
        for (AttributedString l : tasks.render(40, 12)) assertTrue(l.columnLength() <= 40, l.toString());
    }

    // ================================================================== Help view

    @Test
    void helpOverview_realKeys_mcpEndpointWithoutToken_version_commands() {
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.mcp_http_bind_address = "0.0.0.0";
        c.mcp_http_port = "9876";
        c.mcp_http_auth_token = "s3cr3t-T0KEN-value";
        KeyBindings keys = KeyBindings.parse("tasks=F6,Alt+5");
        HelpView v = new HelpView(keys, PlaceholderView.defaultHelp(), PlaceholderView.defaultHelpList(),
            () -> HelpView.McpInfo.of(c, null));
        StringBuilder all = new StringBuilder();
        for (int w : new int[] {60, 80, 120, 200}) {
            List<AttributedString> lines = v.render(w, 400);
            for (AttributedString l : lines) assertTrue(l.columnLength() <= w, l.toString());
            all.append(plain(lines));
        }
        String s = plain(v.render(120, 400));
        assertTrue(s.contains("lynx_index " + LynxIndexCLI.VERSION), s);
        assertTrue(s.contains("F1 / Alt+1") && s.contains("F6 / Alt+5") && s.contains("F10 / Alt+0"), s);
        assertTrue(s.contains("not running in this process") && s.contains("http://0.0.0.0:9876/mcp"), s);
        assertTrue(s.contains("auth on (bearer token required; not shown)"), s);
        assertFalse(all.toString().contains("s3cr3t"), "token never shown");
        for (CommandHelp ch : PlaceholderView.defaultHelpList()) assertTrue(s.contains(ch.name()), ch.name());

        c.mcp_http_auth_token = "None";
        assertTrue(plain(v.render(120, 400)).contains("auth off"));

        // Down selects the first command line, Enter opens its help, Esc goes back
        String first = PlaceholderView.defaultHelpList().get(0).name();
        v.onKey(KeyEvent.of(KeyAction.DOWN));
        v.onKey(KeyEvent.of(KeyAction.ENTER));
        assertEquals(first, v.topic());
        assertTrue(plain(v.render(120, 60)).contains("Help: " + first));
        assertTrue(v.onKey(KeyEvent.of(KeyAction.ESC)));
        assertNull(v.topic());
        assertFalse(v.onKey(KeyEvent.of(KeyAction.ESC)), "Esc on the overview is not consumed");
    }

    @Test
    void helpFromRunningMcpServer_showsListeningPort() throws Exception {
        HelpView.McpInfo m = new HelpView.McpInfo(true, "127.0.0.1", 8765, false);
        HelpView v = new HelpView(null, PlaceholderView.defaultHelp(), PlaceholderView.defaultHelpList(), () -> m);
        String s = plain(v.render(120, 400));
        assertTrue(s.contains("● running") && s.contains("POST http://127.0.0.1:8765/mcp") && s.contains("auth off"), s);
    }

    // ================================================================== status bar

    @Test
    void statusBarShowsTheRunningTaskIndicatorInEveryView() throws Exception {
        BlockingCommand a = blocking("block_s_test");
        cli.getCommandRegistry().register(a, CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(blocking("block_t_test"), CommandLane.EXCLUSIVE);
        RequestScheduler.Request ra = cli.submit(RequestScheduler.Origin.PROMPT, "block_s_test");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        RequestScheduler.Request rb = cli.submit(RequestScheduler.Origin.PROMPT, "block_t_test");
        String act = ShellStatus.activity(cli.getRequestScheduler().running(), 1);
        assertEquals("1 running, 1 queued: block_s_test", act);
        ViewManager vm = new ViewManager(Map.of(), null, () -> new ShellStatus(8765, "x.db", 2, 2, act));
        for (ViewId id : ViewId.values()) {
            vm.select(id);
            List<String> p = vm.render(100, 24).plainLines();
            assertTrue(p.get(23).contains("1 running, 1 queued: block_s_test"), id + ": " + p.get(23));
        }
        // narrow: the indicator outlives the hints and the right-hand segments
        vm.select(ViewId.TASKS);
        String narrow = vm.render(50, 24).plainLines().get(23);
        assertTrue(narrow.contains("1 running"), narrow);
        cli.getRequestScheduler().cancel(rb.id());
        cli.getRequestScheduler().cancel(ra.id());
        assertNull(ShellStatus.activity(List.of(), 0));
    }

    // ================================================================== headless terminal

    @Test
    void headless_f5ShowsRequests_f1ShowsHelp() throws Exception {
        BlockingCommand a = blocking("block_h_test");
        cli.getCommandRegistry().register(a, CommandLane.EXCLUSIVE);
        tasks = cliTasks(loader(List.of()));
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        o.views = Map.of(ViewId.TASKS, tasks);
        h = new TuiHarness(120, 35, o);
        RequestScheduler.Request r = cli.submit(RequestScheduler.Origin.PROMPT, "block_h_test");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        h.send("\033[15~"); // F5
        h.awaitView(ViewId.TASKS);
        h.awaitFrame(f -> f.contains("block_h_test") && f.contains("reconciling 42%") && f.contains("Auto-refresh"), "running request");
        h.send("c");
        h.awaitFrame(f -> f.contains("Cancel request #" + r.id()), "confirm dialog");
        h.send("y");
        h.awaitFrame(f -> f.contains("cancelled"), "cancelled row");
        h.send("\033OP"); // F1
        h.awaitFrame(f -> f.contains("MCP endpoint") && f.contains("Views") && f.contains("↓ "), "help overview");
        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
    }
}
