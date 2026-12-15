// @file_purpose Headless ExternalTerminal tests of the TUI Search view (tickets 1965, 2230): 120x35 and 80x24 runs, long-running command keeps the UI alive, queue strip, published frames stay unchanged
// @keywords SearchViewHeadlessTest SearchView TuiHarness ExternalTerminal headless 120x35 80x24 queue strip Ctrl+X Ctrl+C PgUp PgDn shellOptions published frame
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.*;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class SearchViewHeadlessTest extends SearchViewTestBase {

    private TuiHarness h;

    @AfterEach
    void closeHarness() throws Exception {
        if (h != null) h.close();
    }

    private TuiApp.Options shellOptions(SearchView v) {
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        o.views = Map.of(ViewId.SEARCH, v);
        o.status = () -> {
            int n = 0;
            for (RequestScheduler.Origin or : RequestScheduler.Origin.values()) n += cli.getRequestScheduler().activeCount(or);
            return new ShellStatus(null, "test.db", 1, n);
        };
        return o;
    }

    @Test
    void headless_120x35_runsCommandsAndLongRunningDoesNotFreezeTheUi() throws Exception {
        BlockingCommand a = blocking("block_ui_test");
        cli.getCommandRegistry().register(a, CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(new EchoCommand(), CommandLane.EXCLUSIVE);
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);
        h = new TuiHarness(120, 35, shellOptions(v));
        h.awaitFrame(s -> s.contains("help <cmd>") && s.contains("- Exit"), "welcome banner and command list");

        h.send("version\r");
        String f = h.awaitFrame(s -> s.contains("> version  ✓") && s.contains(LynxIndexCLI.VERSION), "version output");
        assertTrue(f.contains("━━ command"), f);

        h.send("block_ui_test\r");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        h.send("echo_test after\r"); // exclusive: waits behind the blocker
        f = h.awaitFrame(s -> s.contains("> echo_test after  queued #1") && s.contains("queued: 1"), "queued behind the blocker");
        assertTrue(f.contains("running"), f);
        // the UI keeps working: typing, view switching
        h.send("abc");
        h.awaitFrame(s -> s.contains("> abc"), "prompt editable while a request runs");
        h.send("\033OR"); // F3
        h.awaitView(ViewId.SOURCES);
        h.send("\033OQ"); // F2
        h.awaitView(ViewId.SEARCH);
        // Ctrl+C cancels the blocker; the queued version then runs
        h.send("\003");
        h.awaitFrame(s -> s.contains("> block_ui_test  cancelled"), "cancelled");
        h.awaitFrame(s -> s.contains("> echo_test after  ✓") && s.contains("echo:after"), "queued request ran");
        // exit at the prompt
        h.send("\025exit\r"); // Ctrl+U clears "abc"
        h.confirmExit();
        h.awaitEnd();
    }

    /** #2230: JLine's Display mutates the list it was given; a published frame must not change under a reader. */
    @Test
    void headless_120x35_publishedFrameStaysUnchangedWhenTheScreenScrolls() throws Exception {
        cli.getCommandRegistry().register(new EchoCommand(), CommandLane.EXCLUSIVE);
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);
        h = new TuiHarness(120, 35, shellOptions(v));
        h.awaitFrame(s -> s.contains("help <cmd>"), "welcome banner");
        for (int i = 0; i < 30; i++) { // fill the output pane so that every further line scrolls it
            h.send("echo_test fill" + i + "\r");
            String tag = "echo:fill" + i;
            h.awaitFrame(s -> s.contains(tag), tag);
        }
        ViewManager.Frame f1 = h.app.lastFrame();
        List<String> snap = f1.plainLines();
        int frames = h.app.frameCount();
        h.send("echo_test last\r");
        TuiHarness.await(() -> h.app.frameCount() > frames + 1, "more frames rendered");
        h.awaitFrame(s -> s.contains("echo:last"), "last line shown");
        assertEquals(snap, f1.plainLines(), "an already published frame never changes");
        h.send("exit\r");
        h.confirmExit();
        h.awaitEnd();
    }

    @Test
    void headless_80x24_queueStripAndRemove() throws Exception {
        BlockingCommand a = blocking("block_small_test");
        cli.getCommandRegistry().register(a, CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(new EchoCommand(), CommandLane.EXCLUSIVE);
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);
        h = new TuiHarness(80, 24, shellOptions(v));
        h.send("block_small_test\r");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        h.send("echo_test one\r");
        h.send("echo_test two\r");
        String f = h.awaitFrame(s -> s.contains("queued: 2"), "queue strip");
        List<String> rows = h.app.lastFrame().plainLines();
        assertEquals(24, rows.size());
        for (String r : rows) assertTrue(new AttributedString(r).columnLength() <= 80, r);
        int strip = -1;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).contains("queued: 2")) strip = i;
        assertTrue(rows.get(strip + 1).contains("#1  echo_test one"), f);
        assertTrue(rows.get(strip + 2).contains("▸ #2  echo_test two"), f);
        assertTrue(rows.get(strip + 3).startsWith("━━ command"), "strip directly above the prompt: " + f);
        h.send("\030"); // Ctrl+X removes the selected (newest)
        h.awaitFrame(s -> s.contains("> echo_test two  cancelled") && s.contains("queued: 1"), "removed");
        a.release.countDown();
        h.awaitFrame(s -> s.contains("echo:one") && !s.contains("queued: 1"), "rest ran");
        assertFalse(String.join("\n", h.app.lastFrame().plainLines()).contains("echo:two"));
        // PgUp scrolls the pane, PgDn returns
        for (int i = 0; i < 3; i++) h.send("\033[5~");
        h.awaitFrame(s -> s.contains("more lines below"), "scrolled up marker");
        for (int i = 0; i < 6; i++) h.send("\033[6~");
        h.awaitFrame(s -> !s.contains("more lines below"), "back at the bottom");
    }
}
