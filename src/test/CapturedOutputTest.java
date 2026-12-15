// @file_purpose Tests for captured console output (ticket 1962): dispatchCaptured matches the non-interactive run, tables re-flow at pane width, spinners and questions use callbacks.
// @keywords CapturedOutputTest dispatchCaptured runNonInteractive lineListener partialLine narrowWidth resize_reflowsTablesButNotText spinner_reportsStatusAndWritesNothing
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class CapturedOutputTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos, true, StandardCharsets.UTF_8), false));
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    /** What the existing non-interactive run prints for the given argv. */
    private String runNonInteractive(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString(StandardCharsets.UTF_8);
    }

    private CapturedOutput captured(String input, int width) {
        CapturedOutput sink = new CapturedOutput();
        cli.dispatchCaptured(input, sink, () -> width, false, null);
        return sink;
    }

    private void indexSampleSources() throws Exception {
        Path a = tempDir.resolve("alpha.c");
        Files.writeString(a, "int alpha(void) { return 1; }\n");
        runNonInteractive("index_file", a.toString(), "--source", "capture_alpha_source_with_long_name", "--push", "false");
        Path b = tempDir.resolve("beta.c");
        Files.writeString(b, "int beta(void) { return 2; }\n");
        runNonInteractive("index_file", b.toString(), "--source", "capture_beta", "--push", "false");
        runNonInteractive("change_source", "capture_alpha_source_with_long_name",
            "--description", "A fairly long description so that the table needs to wrap or shrink at narrow widths");
    }

    // ---------------------------------------------------------------- equality with the plain run

    @Test
    void help_capturedEqualsNonInteractiveOutput() {
        String expected = runNonInteractive("help");
        CapturedOutput sink = captured("help", 0);
        assertEquals(expected, sink.text());
        assertFalse(sink.text().contains("\u001B["), "No ANSI with colours off");
    }

    @Test
    void listSourcesDetailed_capturedEqualsNonInteractiveOutput() throws Exception {
        indexSampleSources();
        String expected = runNonInteractive("list_sources", "--detailed");
        CapturedOutput sink = captured("list_sources --detailed", 0);
        assertEquals(expected, sink.text());
        assertEquals(1, sink.tables().size(), "The table is kept as structured data");
        assertFalse(sink.text().contains("\u001B["));
    }

    @Test
    void capturedAtWideWidth_equalsUnlimitedOutput() throws Exception {
        indexSampleSources();
        String expected = runNonInteractive("list_sources");
        assertEquals(expected, captured("list_sources", 500).text());
    }

    @Test
    void coloursOn_keepsAnsiStyling() {
        CapturedOutput sink = new CapturedOutput();
        cli.dispatchCaptured("help", sink, () -> 0, true, null);
        assertTrue(sink.text().contains("\u001B["), "ANSI styling is kept in captured lines");
    }

    @Test
    void unknownCommand_returnsFalseAndCapturesError() {
        CapturedOutput sink = new CapturedOutput();
        assertFalse(cli.dispatchCaptured("no_such_command_xyz", sink, 80));
        assertTrue(sink.text().contains("Unknown command: no_such_command_xyz"), sink.text());
    }

    // ---------------------------------------------------------------- no real stdout / stderr

    @Test
    void capturedRun_doesNotTouchSystemOutOrErr() throws Exception {
        indexSampleSources();
        PrintStream origOut = System.out;
        PrintStream origErr = System.err;
        ByteArrayOutputStream fakeOut = new ByteArrayOutputStream();
        ByteArrayOutputStream fakeErr = new ByteArrayOutputStream();
        CapturedOutput sink = new CapturedOutput();
        try {
            System.setOut(new PrintStream(fakeOut, true));
            System.setErr(new PrintStream(fakeErr, true));
            cli.dispatchCaptured("list_sources --detailed", sink, 80);
            cli.dispatchCaptured("help", sink, 80);
            cli.dispatchCaptured("grep alpha", sink, 80);
        } finally {
            System.setOut(origOut);
            System.setErr(origErr);
        }
        assertEquals("", fakeOut.toString(), "stdout untouched");
        assertFalse(fakeErr.toString().contains("grep:"), "grep progress must not go to stderr");
        assertTrue(sink.text().contains("int alpha(void)"), sink.text());
    }

    @Test
    void lineListener_seesEveryLineInOrder() throws Exception {
        indexSampleSources();
        CapturedOutput sink = new CapturedOutput();
        List<String> seen = new ArrayList<>();
        sink.setLineListener(seen::add);
        cli.dispatchCaptured("list_sources", sink, () -> 60, false, null);
        assertEquals(sink.lines(), seen);
    }

    @Test
    void partialLine_isCommittedWhenCommandEnds() {
        CapturedOutput sink = new CapturedOutput();
        ConsoleOutput out = new CapturedConsole(sink, false, null);
        out.print("phase ... ");
        assertEquals(List.of(), sink.lines(), "unterminated line stays pending");
        out.println("ok");
        out.print("tail");
        sink.flushPartial();
        assertEquals(List.of("phase ... ok", "tail"), sink.lines());
    }

    // ---------------------------------------------------------------- width and re-flow

    @Test
    void narrowWidth_tableFitsPane() throws Exception {
        indexSampleSources();
        CapturedOutput sink = captured("list_sources --detailed", 60);
        for (String line : sink.lines()) {
            if (line.startsWith("|") || line.startsWith("+")) {
                assertTrue(line.length() <= 60, "table line wider than pane: " + line);
            }
        }
        assertTrue(sink.text().contains("..."), "Cells are truncated to fit");
    }

    @Test
    void resize_reflowsTablesButNotText() throws Exception {
        indexSampleSources();
        CapturedOutput sink = new CapturedOutput();
        sink.stream().println("before table");
        cli.dispatchCaptured("list_sources", sink, () -> 200, false, null);

        List<String> wide = sink.render(200);
        List<String> narrow = sink.render(40);
        assertEquals(sink.lines(), wide, "Rendering at the capture width is the captured output");
        assertNotEquals(wide, narrow, "Narrow width re-flows the table");
        assertEquals("before table", narrow.get(0), "Text lines are unchanged");
        int maxNarrow = narrow.stream().filter(l -> l.startsWith("|") || l.startsWith("+"))
            .mapToInt(String::length).max().orElse(0);
        int maxWide = wide.stream().filter(l -> l.startsWith("|") || l.startsWith("+"))
            .mapToInt(String::length).max().orElse(0);
        assertTrue(maxNarrow <= 40, "narrow table fits 40 columns, got " + maxNarrow);
        assertTrue(maxWide > 40, "wide table uses its natural width, got " + maxWide);
    }

    @Test
    void banner_isFittedToWidth() {
        CapturedOutput sink = new CapturedOutput();
        ConsoleOutput out = new CapturedConsole(sink, false, () -> 20);
        out.printBanner("A very long banner title that does not fit");
        for (String line : sink.lines()) assertEquals(20, line.length(), line);
        assertEquals(20, out.horizontalLine('-').length());
    }

    // ---------------------------------------------------------------- spinner and questions

    @Test
    void spinner_reportsStatusAndWritesNothing() {
        CapturedOutput sink = new CapturedOutput();
        List<String> status = new ArrayList<>();
        sink.setStatusListener(status::add);
        ConsoleOutput out = new CapturedConsole(sink, true, () -> 80);
        try (ConsoleOutput.Spinner s = out.createSpinner("Working")) {
            s.start();
        }
        sink.flushPartial();
        assertEquals(List.of(), sink.lines(), "No control sequences in the captured buffer");
        assertEquals(2, status.size());
        assertEquals("Working", status.get(0));
        assertNull(status.get(1), "stop clears the status");
    }

    /** A test-only command that asks a question through Command.getParameter. */
    private static final class AskCommand extends Command {
        String answer = "unset";

        AskCommand() { super("ask_capture_test", "test command that asks a question"); }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            answer = getParameter(cli, arg, "Your name", "anon", false);
            cli.getConsole().println("answer=" + answer);
        }
    }

    @Test
    void questions_goThroughCallbackNeverStdin() {
        AskCommand cmd = new AskCommand();
        cli.getCommandRegistry().register(cmd, CommandLane.READ);
        List<String> asked = new ArrayList<>();
        CapturedOutput sink = new CapturedOutput();
        cli.dispatchCaptured("ask_capture_test", sink, () -> 80, false, (prompt, def) -> {
            asked.add(prompt + "|" + def);
            return "Alice";
        });
        assertEquals(List.of("Your name|anon"), asked);
        assertEquals("Alice", cmd.answer);
        assertEquals(List.of("answer=Alice"), sink.lines());
        assertFalse(cli.isStrictNonInteractive(), "strict mode is restored after the call");
    }

    @Test
    void questions_withoutCallbackUseDefault() {
        AskCommand cmd = new AskCommand();
        cli.getCommandRegistry().register(cmd, CommandLane.READ);
        CapturedOutput sink = new CapturedOutput();
        cli.dispatchCaptured("ask_capture_test", sink, 80);
        assertEquals("anon", cmd.answer);
    }

    @Test
    void queuedProgramArgs_areNotConsumedByCapturedCommand() {
        AskCommand cmd = new AskCommand();
        cli.getCommandRegistry().register(cmd, CommandLane.READ);
        cli.initializeArgs(new String[] {"queued_arg"});
        cli.dispatchCaptured("ask_capture_test", new CapturedOutput(), 80);
        assertEquals("anon", cmd.answer);
        assertTrue(cli.hasMoreArgs(), "program args are restored untouched");
        assertEquals("queued_arg", cli.getNextArg());
    }
}
