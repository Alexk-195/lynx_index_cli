// @file_purpose Tests of the TUI Search view (ticket 1965): prompt output equal to the old REPL dispatch on a sample command set, queue order and positions, Ctrl+X remove, Ctrl+C cancel and quit, queue full, view commands
// @keywords SearchViewTest SearchView queued #1 queue strip Ctrl+X Ctrl+C cancel submit order read lane exclusive lane queue full clear paste welcome old REPL diff stripAnsi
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
public class SearchViewTest extends SearchViewTestBase {

    // ================================================================== same output as the old REPL

    @Test
    void statusHints_ctrlCWording_exitNotQuit() {
        SearchView v = view(5);
        assertTrue(v.statusHints().contains("Ctrl+C exit"), v.statusHints().toString());
        for (String h : v.statusHints()) assertFalse(h.contains("quit"), h);
    }

    @Test
    void prompt_outputEqualsOldReplDispatch_onSampleCommands() throws Exception {
        Path src = tempDir.resolve("srcdir");
        Files.createDirectories(src);
        Path f = src.resolve("hello_world.c");
        Files.writeString(f, "int main(void) {\n  return 0; /* hello */\n}\n");
        assertTrue(cli.dispatch(cli.getConsole(), "index_file " + f + " --source demo --push false"));

        String[] sample = {
            "help", "help find_files", "version", "list_sources", "list_sources --detailed true",
            "find_files hello", "find_files nothing_matches_this", "list_folder --source demo", "recent --source demo",
            "read_file_lines " + f + " --start_line 1 --end_line 3", "no_such_command",
        };
        int width = 120;
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);
        v.render(width, 30); // sets the pane width the commands are fitted to
        for (String cmd : sample) {
            // old REPL: dispatch on the shared console
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            ConsoleOutput old = new ConsoleOutput(new PrintStream(buf, true, StandardCharsets.UTF_8), false);
            old.setOutputWidthProvider(() -> width);
            cli.dispatch(old, cmd);
            List<String> expected = strip(List.of(buf.toString(StandardCharsets.UTF_8).split("\n", -1)));
            if (!expected.isEmpty() && expected.get(expected.size() - 1).isEmpty()) expected.remove(expected.size() - 1);

            type(v, cmd);
            RequestScheduler.Request r = last(v);
            assertTrue(r.await(T), cmd);
            assertEquals(expected, strip(r.output().render(width)), "same text as the old REPL: " + cmd);
        }
        // and the pane shows each command's echo followed by its output, in submit order
        String pane = String.join("\n", v.pane().plainLines(width));
        int at = pane.indexOf("Available commands:");
        assertTrue(at >= 0, "welcome banner first");
        for (String cmd : sample) {
            int i = pane.indexOf("> " + cmd, at);
            assertTrue(i > at, "echo of " + cmd + " after the previous one");
            at = i;
        }
        assertTrue(pane.contains("Unknown command: no_such_command"));
    }

    // ================================================================== queue

    @Test
    void queue_positionsOrderRemoveAndCancel() throws Exception {
        BlockingCommand a = blocking("block_a_test");
        BlockingCommand b = blocking("block_b_test");
        BlockingCommand c = blocking("block_c_test");
        for (Command cmd : List.of(a, b, c)) cli.getCommandRegistry().register(cmd, CommandLane.EXCLUSIVE);
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);

        type(v, "block_a_test");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        type(v, "block_b_test");
        type(v, "block_c_test");
        List<RequestScheduler.Request> q = v.queuedRequests();
        assertEquals(List.of("block_b_test", "block_c_test"), q.stream().map(RequestScheduler.Request::commandLine).toList());
        String screen = plain(v.render(100, 30));
        assertTrue(screen.contains("> block_b_test  queued #1"), screen);
        assertTrue(screen.contains("> block_c_test  queued #2"), screen);
        assertTrue(screen.contains("> block_a_test  "), screen);
        assertTrue(screen.contains("running"), screen);
        assertTrue(screen.contains("queued: 2"), "queue strip above the prompt: " + screen);
        assertTrue(screen.contains(" ▸ #2  block_c_test"), "newest entry selected: " + screen);
        assertTrue(v.statusHints().contains("2 queued"), v.statusHints().toString());

        // select the older entry and remove it with Ctrl+X
        assertTrue(v.onKey(key(KeyAction.QUEUE_PREV)));
        assertEquals("block_b_test", v.selectedQueued().commandLine());
        assertTrue(v.onKey(key(KeyAction.CTRL_X)));
        RequestScheduler.Request rb = q.get(0);
        assertTrue(rb.await(T));
        assertEquals(RequestScheduler.State.CANCELLED, rb.state());
        assertEquals(List.of("block_c_test"), v.queuedRequests().stream().map(RequestScheduler.Request::commandLine).toList());
        screen = plain(v.render(100, 30));
        assertTrue(screen.contains("> block_b_test  cancelled"), screen);
        assertTrue(screen.contains("> block_c_test  queued #1"), screen);

        // the prompt stays editable while a request runs
        v.onKey(new KeyEvent(KeyAction.CHAR, "x"));
        assertEquals("x", v.widget().text());
        v.widget().clear();

        // Ctrl+C cancels the running request; c then runs
        RequestScheduler.Request ra = v.activeRequests().get(0);
        assertTrue(v.onKey(key(KeyAction.CTRL_C)), "first Ctrl+C is consumed (cancel)");
        assertTrue(ra.await(T));
        assertEquals(RequestScheduler.State.CANCELLED, ra.state());
        assertTrue(c.entered.await(T, TimeUnit.MILLISECONDS));
        screen = plain(v.render(100, 30));
        assertTrue(screen.contains("Cancelled: block_a_test"), screen);
        assertTrue(screen.contains("Ctrl+C again to exit"), screen);

        // c is running: Ctrl+C cancels it too; a second one is left to the shell (quit)
        RequestScheduler.Request rc = q.get(1);
        assertTrue(v.onKey(key(KeyAction.CTRL_C)));
        assertFalse(v.onKey(key(KeyAction.CTRL_C)), "second Ctrl+C quits");
        assertTrue(rc.await(T));
        v.onTick();
        assertTrue(v.activeRequests().isEmpty());
        assertFalse(v.onKey(key(KeyAction.CTRL_C)), "nothing running, empty prompt: quit");
        v.onKey(new KeyEvent(KeyAction.CHAR, "y"));
        assertTrue(v.onKey(key(KeyAction.CTRL_C)), "nothing running: Ctrl+C clears the line");
        assertEquals("", v.widget().text());
        assertFalse(v.onKey(key(KeyAction.CTRL_D)), "Ctrl+D on an empty prompt quits");
    }

    @Test
    void queue_outputStaysInSubmitOrder_whenReadsFinishOutOfOrder() throws Exception {
        BlockingCommand slow = blocking("slow_read_test");
        cli.getCommandRegistry().register(slow, CommandLane.READ);
        cli.getCommandRegistry().register(new EchoCommand(), CommandLane.READ);
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);
        type(v, "slow_read_test");
        assertTrue(slow.entered.await(T, TimeUnit.MILLISECONDS));
        type(v, "echo_test second");
        RequestScheduler.Request fast = last(v);
        assertTrue(fast.await(T), "the read lane runs it next to the slow one");
        slow.release.countDown();
        assertTrue(v.activeRequests().get(0).await(T));
        List<String> lines = v.pane().plainLines(100);
        int slowEcho = -1, slowDone = -1, fastEcho = -1, fastOut = -1;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            if (l.startsWith("> slow_read_test")) slowEcho = i;
            if (l.equals("slow_read_test done")) slowDone = i;
            if (l.startsWith("> echo_test second")) fastEcho = i;
            if (l.equals("echo:second")) fastOut = i;
        }
        assertTrue(slowEcho >= 0 && slowEcho < slowDone && slowDone < fastEcho && fastEcho < fastOut, lines.toString());
    }

    @Test
    void queue_full_refusesWithMessage() throws Exception {
        BlockingCommand a = blocking("block_full_test");
        cli.getCommandRegistry().register(a, CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(blocking("block_q_test"), CommandLane.EXCLUSIVE);
        SearchView v = view(2);
        type(v, "block_full_test");
        assertTrue(a.entered.await(T, TimeUnit.MILLISECONDS));
        type(v, "block_q_test 1");
        type(v, "block_q_test 2");
        type(v, "block_q_test 3");
        assertEquals(2, v.queuedRequests().size());
        String screen = plain(v.render(140, 30));
        assertTrue(screen.contains("> block_q_test 3"), screen);
        assertTrue(screen.contains("queue full: 2 commands are waiting"), screen);
        a.release.countDown();
    }

    @Test
    void viewCommands_clearMultiLinePasteAndWelcome() throws Exception {
        cli.getCommandRegistry().register(new EchoCommand(), CommandLane.READ);
        SearchView v = view(SearchView.DEFAULT_MAX_QUEUED);
        String screen = String.join("\n", v.pane().plainLines(120));
        assertTrue(screen.contains("Lynx Index - Text Search Engine"), screen);
        assertTrue(screen.contains("Available commands:"), screen);
        assertTrue(screen.contains("help <cmd>"), screen);

        type(v, "clear");
        assertEquals(0, v.pane().blockCount());

        // a pasted multi-line text runs each line in order
        v.onKey(new KeyEvent(KeyAction.PASTE, "echo_test one\necho_test two"));
        v.onKey(new KeyEvent(KeyAction.ENTER, "\r"));
        List<RequestScheduler.Request> rs = v.activeRequests();
        assertEquals(2, rs.size());
        for (RequestScheduler.Request r : rs) assertTrue(r.await(T));
        String text = String.join("\n", v.pane().plainLines(120));
        assertTrue(text.indexOf("echo:one") < text.indexOf("echo:two") && text.indexOf("echo:one") >= 0, text);
    }
}
