// @file_purpose Headless tests of the running TUI shell (ticket 1964) on a TuiHarness: view selection, Tab/unbound keys, F9 menu, F10 exit + confirm, resize relayout, input EOF, terminal restore, mouse switch, plain fallback
// @keywords TuiShellTest TuiHarness headless F1 F10 Alt+1 Esc+digit resize relayout terminal restore ISIG rmcup mouse tracking PlainShell canRun
import lynxindex.Database;
import lynxindex.Log;
import lynxindex.LynxIndexCLI;
import lynxindex.LynxIndexConfiguration;
import lynxindex.ConsoleOutput;
import lynxindex.tui.*;
import org.jline.terminal.Attributes;
import org.jline.terminal.Size;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class TuiShellTest {

    @TempDir
    Path tempDir;

    private TuiHarness h;

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
        if (Database.isInitialized()) Database.close();
    }

    // ================================================================== running shell

    @Test
    void viewSelection_byFKeyAltNumberAndEscDigit() throws Exception {
        TuiApp.Options o = TuiHarness.options();
        o.keyTimeoutMs = 400; // Esc then digit typed "within the key timeout"
        h = new TuiHarness(120, 35, o);
        assertEquals(ViewId.SEARCH, h.app.viewManager().activeId(), "Search is the default view");
        for (Object[] row : TuiKeysTest.VIEW_KEYS) {
            ViewId id = (ViewId) row[0];
            ViewId away = id == ViewId.SEARCH ? ViewId.SOURCES : ViewId.SEARCH;
            String awayKey = away == ViewId.SEARCH ? "\033OQ" : "\033OR";
            for (String seq : (String[]) row[1]) {
                h.send(awayKey);
                h.awaitView(away);
                h.send(seq);
                h.awaitView(id);
            }
            // Esc, a short pause, then the digit: the third fallback
            h.send(awayKey);
            h.awaitView(away);
            h.send("\033");
            Thread.sleep(30);
            h.send(String.valueOf(id.ordinal() + 1));
            h.awaitView(id);
        }
        String frame = h.awaitFrame(f -> f.contains("Tasks"), "tasks frame");
        assertTrue(frame.lines().findFirst().orElse("").contains("F5 Tasks"), frame);
    }

    @Test
    void tabAndUnboundKeysGoToTheActiveView() throws Exception {
        h = new TuiHarness(100, 30, TuiHarness.options());
        h.send("\t");
        h.send("\033[5~");
        PlaceholderView search = (PlaceholderView) h.app.viewManager().view(ViewId.SEARCH);
        TuiHarness.await(() -> {
            try {
                return h.onLoop(search::received).size() >= 2;
            } catch (Exception e) {
                return false;
            }
        }, "keys at view");
        List<String> got = h.onLoop(search::received);
        assertTrue(got.get(0).startsWith("TAB"), got.toString());
        assertTrue(got.get(1).startsWith("PAGE_UP"), got.toString());
        assertEquals(ViewId.SEARCH, h.app.viewManager().activeId(), "Tab does not switch views");
        h.awaitFrame(f -> f.contains("TAB ^I"), "key probe shows Tab");
    }

    @Test
    void f9_showsNotImplementedMenu_escCloses() throws Exception {
        h = new TuiHarness(100, 30, TuiHarness.options());
        h.send("\033[20~");
        h.awaitFrame(f -> f.contains("not implemented"), "menu message");
        h.send("\033");
        h.awaitFrame(f -> !f.contains("not implemented"), "menu closed by Esc");
        assertEquals(ViewId.SEARCH, h.app.viewManager().activeId());
        // Alt+9 is the same key
        h.send("\0339");
        h.awaitFrame(f -> f.contains("not implemented"), "menu via Alt+9");
    }

    @Test
    void f10_alwaysAsksForConfirmation_idle() throws Exception {
        h = new TuiHarness(100, 30, TuiHarness.options());
        h.send("\033[21~");
        h.awaitFrame(f -> f.contains("Exit lynx_index?") && f.contains("Really exit?") && !f.contains("Exit anyway?"), "idle question");
        assertFalse(h.app.viewManager().exitRequested());
        h.send("\033[21~"); // a second F10 does not stack another dialog: it is swallowed by the question
        h.send("x");
        h.send("n");
        h.awaitFrame(f -> !f.contains("Exit lynx_index?"), "closed by n; no second dialog behind it");
        assertFalse(h.app.viewManager().exitRequested());
        h.send("\033[21~");
        h.awaitFrame(f -> f.contains("Really exit?"), "asked again");
        h.send("\033");
        h.awaitFrame(f -> !f.contains("Really exit?"), "closed by Esc");
        assertFalse(h.app.viewManager().exitRequested());
        h.send("\0330"); // Alt+0
        h.awaitFrame(f -> f.contains("Really exit?"), "asked via Alt+0");
        h.send("\r"); // Enter confirms
        h.awaitEnd();
        assertTrue(h.app.isRestored());
    }

    @Test
    void ctrlC_atIdlePrompt_asksAndYConfirms() throws Exception {
        h = new TuiHarness(100, 30, TuiHarness.options());
        h.send("\003");
        h.awaitFrame(f -> f.contains("Really exit?"), "question via Ctrl+C");
        assertFalse(h.app.viewManager().exitRequested());
        h.send("y");
        h.awaitEnd();
        assertTrue(h.app.isRestored());
    }

    @Test
    void f10_asksForConfirmationWhileRequestsRun() throws Exception {
        AtomicInteger running = new AtomicInteger(2);
        TuiApp.Options o = TuiHarness.options();
        o.status = () -> new ShellStatus(8765, "/tmp/x.db", 3, running.get());
        h = new TuiHarness(100, 30, o);
        h.send("\033[21~");
        h.awaitFrame(f -> f.contains("Exit anyway?") && f.contains("2 requests are running"), "confirm dialog");
        h.send("x"); // other keys are swallowed by the question
        h.send("n");
        h.awaitFrame(f -> !f.contains("Exit anyway?"), "dialog closed by n");
        assertFalse(h.app.viewManager().exitRequested());
        h.send("\0330"); // Alt+0 = F10
        h.awaitFrame(f -> f.contains("Exit anyway?"), "confirm again");
        h.send("\033");
        h.awaitFrame(f -> !f.contains("Exit anyway?"), "dialog closed by Esc");
        h.send("\003"); // unconsumed Ctrl+C asks as well
        h.awaitFrame(f -> f.contains("Exit anyway?"), "confirm via Ctrl+C");
        h.send("y");
        h.awaitEnd();
    }

    @Test
    void resize_relayoutsTheWholeScreen() throws Exception {
        h = new TuiHarness(120, 35, TuiHarness.options());
        h.awaitFrame(f -> f.lines().count() == 35, "120x35 frame");
        assertEquals(120, h.app.lastFrame().lines().get(0).columnLength());
        h.terminal.setSize(new Size(80, 24)); // no WINCH: the size poll must notice
        TuiHarness.await(() -> h.app.lastFrame().lines().size() == 24, "24 rows after resize");
        ViewManager.Frame small = h.app.lastFrame(); // one captured frame for all asserts below
        List<AttributedString> lines = small.lines();
        assertEquals(80, lines.get(0).columnLength(), "tab bar spans the new width");
        assertEquals(80, lines.get(23).columnLength(), "status bar spans the new width");
        assertTrue(lines.get(0).toString().stripTrailing().endsWith("F10 Exit"), "exit key in the tab bar");
        assertTrue(lines.get(23).toString().contains("sources") || lines.get(23).toString().contains("mcp"), "status bar is the last line");
        assertTrue(lines.get(22).toString().startsWith("> "), "prompt above the status bar");
        assertEquals(22, small.cursorRow(), "cursor on the prompt row");
        h.terminal.setSize(new Size(120, 35));
        TuiHarness.await(() -> h.app.lastFrame().lines().size() == 35, "35 rows again");
    }

    @Test
    void inputEof_endsTheShellAndRestoresTheTerminal() throws Exception {
        h = new TuiHarness(100, 30, TuiHarness.options());
        h.keys.close();
        h.awaitEnd();
        assertTrue(h.app.isRestored());
    }

    @Test
    void terminalIsRestoredOnExit() throws Exception {
        TuiApp.Options o = TuiHarness.options();
        o.captureStdStreams = true;
        PrintStream out = System.out;
        PrintStream err = System.err;
        h = new TuiHarness(100, 30, o);
        Attributes during = h.onLoop(() -> new Attributes(h.terminal.getAttributes()));
        assertFalse(during.getLocalFlag(Attributes.LocalFlag.ISIG), "ISIG cleared: Ctrl+C is a key");
        assertFalse(during.getLocalFlag(Attributes.LocalFlag.ICANON), "raw mode");
        assertTrue(h.onLoop(Log::isConsoleSuspended), "stderr log handler suspended while the UI is up");
        assertNotSame(err, h.onLoop(() -> System.err), "stray stderr is buffered while the UI is up");
        String raw = h.screenBytes();
        assertTrue(raw.contains("\033[?1049h"), "alternate screen entered");
        assertTrue(raw.contains("\033[?1h"), "keypad mode entered");
        assertTrue(raw.contains("\033[?1000h"), "mouse tracking on");

        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
        Attributes after = h.terminal.getAttributes();
        for (Attributes.LocalFlag f : new Attributes.LocalFlag[] {
                Attributes.LocalFlag.ISIG, Attributes.LocalFlag.ICANON, Attributes.LocalFlag.ECHO}) {
            assertEquals(h.before.getLocalFlag(f), after.getLocalFlag(f), f + " restored");
        }
        raw = h.screenBytes();
        assertTrue(raw.lastIndexOf("\033[?1049l") > raw.lastIndexOf("\033[?1049h"), "alternate screen left");
        assertTrue(raw.contains("\033[?1000l"), "mouse tracking off");
        assertTrue(raw.contains("\033[?1l"), "keypad mode off");
        assertSame(out, System.out);
        assertSame(err, System.err);
        assertFalse(Log.isConsoleSuspended());
    }

    @Test
    void mouseTrackingIsSwitchable() throws Exception {
        TuiApp.Options o = TuiHarness.options();
        o.mouse = false;
        h = new TuiHarness(100, 30, o);
        assertFalse(h.screenBytes().contains("\033[?1000h"), "mouse off at start");
        h.app.setMouseTracking(true);
        TuiHarness.await(() -> h.screenBytes().contains("\033[?1000h"), "mouse on");
        h.app.setMouseTracking(false);
        TuiHarness.await(() -> h.screenBytes().contains("\033[?1000l"), "mouse off again");
    }

    // ================================================================== canRun / plain fallback

    @Test
    void canRun_needsTtyTermAndSize() {
        Map<String, String> env = Map.of("TERM", "xterm-256color");
        assertTrue(TuiApp.canRun(env, true, 40, 10));
        assertFalse(TuiApp.canRun(env, false, 120, 35), "no TTY");
        assertFalse(TuiApp.canRun(Map.of("TERM", "dumb"), true, 120, 35), "dumb terminal");
        assertFalse(TuiApp.canRun(Map.of(), true, 120, 35), "TERM unset");
        assertFalse(TuiApp.canRun(Map.of("TERM", "xterm", "LYNX_INDEX_PLAIN", "1"), true, 120, 35), "forced plain");
        assertTrue(TuiApp.canRun(Map.of("TERM", "xterm", "LYNX_INDEX_PLAIN", "0"), true, 120, 35));
        assertFalse(TuiApp.canRun(env, true, 39, 10), "too narrow");
        assertFalse(TuiApp.canRun(env, true, 40, 9), "too low");
        assertFalse(TuiApp.canRun(), "the test JVM has no TTY");
    }

    @Test
    void plainShell_runsLinesUntilExit() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("plain.db").toString());
        LynxIndexCLI cli = new LynxIndexCLI();
        cli.initialize();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        cli.setConsole(new ConsoleOutput(new PrintStream(out, true, StandardCharsets.UTF_8), false));
        ByteArrayOutputStream prompts = new ByteArrayOutputStream();
        int code = PlainShell.run(cli, new ByteArrayInputStream("version\n\nexit\nlist_sources\n".getBytes(StandardCharsets.UTF_8)),
            "idx> ", new PrintStream(prompts, true, StandardCharsets.UTF_8));
        assertEquals(0, code);
        String text = out.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains(LynxIndexCLI.VERSION), text);
        assertFalse(text.contains("SOURCE"), "nothing runs after exit: " + text);
        assertTrue(prompts.toString(StandardCharsets.UTF_8).startsWith("idx> "));
        assertFalse(cli.isStrictNonInteractive(), "strict mode restored");
    }
}
