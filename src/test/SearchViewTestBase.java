// @file_purpose Abstract fixture shared by SearchViewTest and SearchViewHeadlessTest: temp DB, CLI with unreachable Meili, view factory, key/type/plain/strip/last helpers and the blocking(...) factory over the shared BlockingCommand and the EchoCommand test command
// @keywords SearchViewTestBase test base fixture LynxIndexCLI TempDir SearchView BlockingCommand EchoCommand view type key plain strip last PromptWidget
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

public abstract class SearchViewTestBase {

    static final long T = 10_000;

    @TempDir
    Path tempDir;

    LynxIndexCLI cli;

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
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    static BlockingCommand blocking(String hotword) {
        return new BlockingCommand(hotword).cancellable("while blocking").announce().timeout(T);
    }

    static final class EchoCommand extends Command {
        EchoCommand() { super("echo_test", "prints its argument"); }

        @Override
        public void execute(LynxIndexCLI cli, String arg) {
            cli.getConsole().println("echo:" + arg.trim());
        }
    }

    SearchView view(int maxQueued) {
        PromptWidget w = PromptWidget.withHistory(new HistoryLineEditor(new LineEditor(), new PromptInputHistory()));
        return new SearchView(cli, w, maxQueued);
    }

    static KeyEvent key(KeyAction a) {
        return new KeyEvent(a, "");
    }

    static void type(SearchView v, String text) {
        for (int i = 0; i < text.length(); i++) v.onKey(new KeyEvent(KeyAction.CHAR, String.valueOf(text.charAt(i))));
        v.onKey(new KeyEvent(KeyAction.ENTER, "\r"));
    }

    static String plain(List<AttributedString> lines) {
        StringBuilder sb = new StringBuilder();
        for (AttributedString l : lines) sb.append(l.toString()).append('\n');
        return sb.toString();
    }

    static List<String> strip(List<String> ansi) {
        List<String> out = new ArrayList<>();
        for (String s : ansi) out.add(AttributedString.fromAnsi(s).toString());
        return out;
    }

    static RequestScheduler.Request last(SearchView v) {
        List<RequestScheduler.Request> a = v.activeRequests();
        return a.get(a.size() - 1);
    }
}
