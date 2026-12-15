// @file_purpose End-to-end headless test of the combined application (ticket 1969): real AppRuntime with HTTP MCP, all five real views on a JLine ExternalTerminal over pipes, scripted keystrokes and text frame snapshots as assertions
// @keywords TuiEndToEndTest end to end AppRuntime ExternalTerminal frame snapshot scripted keystrokes run command scroll switch views cancel quit MCP log live tool call Tasks Sources Help Ctrl+C resize 80x24 terminal restored
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lynxindex.*;
import lynxindex.commands.Command;
import lynxindex.tui.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.jline.terminal.Size;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The same wiring as {@code TuiLauncher.runDefault} (runtime, Search/Sources/MCP log/Help/Tasks views, status
 * bar) but on a headless terminal, driven by keystrokes. Assertions read the text of the last frame.
 */
@Timeout(value = 90, unit = TimeUnit.SECONDS)
public class TuiEndToEndTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private AppRuntime runtime;
    private TuiHarness h;
    private BlockingCommand blocker;

    @BeforeEach
    void setUp() throws Exception {
        Path db = tempDir.resolve("e2e.db");
        Path cfg = tempDir.resolve("config.json");
        Files.writeString(cfg, "{\n  \"database_name\": \"" + db + "\",\n"
            + "  \"mcp_http_enabled\": \"False\",\n  \"mcp_http_auth_token\": \"None\",\n"
            + "  \"auto_refresh_enabled\": \"False\",\n  \"meili_host\": \"http://127.0.0.1:1\"\n}\n");
        AppRuntime.Options ro = new AppRuntime.Options();
        ro.configPath = cfg.toString();
        ro.databasePath = db.toString();
        ro.mcp = true;
        ro.mcpPort = 0;
        ro.mcpBindAddress = "127.0.0.1";
        runtime = new AppRuntime(ro);
        runtime.start();
        runtime.getConfig().mcp_http_auth_token = "None";
        blocker = new BlockingCommand("e2e_block").cancellable("while blocking").announce().quiet().timeout(20_000);
        runtime.getCli().getCommandRegistry().register(blocker, CommandLane.EXCLUSIVE);

        TuiApp.Options o = TuiApp.Options.fromConfig(runtime.getConfig());
        o.captureStdStreams = false;
        SearchView search = SearchView.create(runtime.getCli(), o);
        SourcesView sources = new SourcesView(new SourcesModel.DbLoader(runtime.getConfig()), search::prefill);
        o.status = ShellStatus.fromRuntime(runtime, sources::sourceCount);
        o.views = Map.of(ViewId.SEARCH, search, ViewId.SOURCES, sources,
            ViewId.MCP_LOG, new McpLogView(runtime.getEventBus()),
            ViewId.HELP, new HelpView(o.keys, PlaceholderView.defaultHelp(), PlaceholderView.defaultHelpList(),
                HelpView.McpInfo.fromRuntime(runtime)),
            ViewId.TASKS, TasksView.fromRuntime(runtime));
        h = new TuiHarness(120, 35, o);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
        if (runtime != null) runtime.close();
        if (Database.isInitialized()) Database.close();
    }

    private void mcpCall(String tool) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
            + "\",\"arguments\":{}}}";
        HttpRequest req = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + runtime.getMcpServer().getPort() + "/mcp"))
            .header("Content-Type", "application/json").timeout(Duration.ofSeconds(10))
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> r = HttpClient.newHttpClient().send(req, HttpResponse.BodyHandlers.ofString());
        JsonNode root = MAPPER.readTree(r.body());
        assertFalse(root.has("error"), r.body());
    }

    @Test
    void mainFlows_runScrollSwitchViewsCancelResizeQuit() throws Exception {
        // start: banner in the Search view, hint bar with all view keys, status bar
        String f = h.awaitFrame(s -> s.contains("help <cmd>") && s.contains("- Exit"), "welcome banner");
        java.util.List<String> rows = h.app.lastFrame().plainLines(); // one captured frame
        assertEquals(35, rows.size());
        String first = rows.get(0);
        for (String k : new String[] {"F1 Help", "F2 Search", "F3 Sources", "F4 MCP", "F5 Tasks", "F10 Exit"}) {
            assertTrue(first.contains(k) || f.contains(k), k + " missing: " + first);
        }

        // run a command from the prompt
        h.send("version\r");
        f = h.awaitFrame(s -> s.contains("> version  ✓") && s.contains(LynxIndexCLI.VERSION), "version output");
        assertTrue(f.contains("━━ command"), f);

        // scroll: a long output, PgUp shows the marker, PgDn returns to the bottom
        h.send("help\r");
        h.awaitFrame(s -> s.contains("help <command> - Show detailed help"), "help output (end of the list)");
        for (int i = 0; i < 3; i++) h.send("\033[5~");
        h.awaitFrame(s -> s.contains("more lines below"), "scrolled-up marker");
        for (int i = 0; i < 12; i++) h.send("\033[6~");
        h.awaitFrame(s -> !s.contains("more lines below"), "back at the bottom");

        // switch through all views by F-key and Alt+number, then back
        h.send("\033OP"); // F1
        h.awaitView(ViewId.HELP);
        h.awaitFrame(s -> s.contains("Help"), "help view");
        h.send("\0333"); // Alt+3
        h.awaitView(ViewId.SOURCES);
        h.awaitFrame(s -> s.contains("Sources"), "sources view");
        h.send("\033OS"); // F4
        h.awaitView(ViewId.MCP_LOG);
        h.send("\0335"); // Alt+5
        h.awaitView(ViewId.TASKS);
        h.awaitFrame(s -> s.contains("Tasks"), "tasks view");

        // a live MCP tool call shows up in the MCP log view
        h.send("\033OS");
        h.awaitView(ViewId.MCP_LOG);
        mcpCall("list_sources");
        h.awaitFrame(s -> s.contains("list_sources"), "MCP call in the MCP log");

        // back to Search; cancel a running request with Ctrl+C
        h.send("\033OQ");
        h.awaitView(ViewId.SEARCH);
        h.send("e2e_block\r");
        assertTrue(blocker.entered.await(10, TimeUnit.SECONDS));
        h.awaitFrame(s -> s.contains("e2e_block started"), "blocker running");
        h.send("\003");
        h.awaitFrame(s -> s.contains("> e2e_block  cancelled"), "cancelled");

        // live resize to 80x24: every row fits the new width
        h.terminal.setSize(new Size(80, 24));
        h.awaitFrame(s -> h.app.lastFrame().plainLines().size() == 24, "80x24 frame");
        for (String r : h.app.lastFrame().plainLines()) {
            assertTrue(new org.jline.utils.AttributedString(r).columnLength() <= 80, r);
        }

        // quit: F10 at an idle prompt asks, Enter leaves the loop and restores the terminal
        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
        assertTrue(h.app.isRestored());
    }

    @Test
    void ctrlD_onEmptyPromptQuits() throws Exception {
        h.awaitFrame(s -> s.contains("- Exit"), "banner");
        h.send("\004");
        h.confirmExit();
        h.awaitEnd();
        assertTrue(h.app.isRestored());
    }
}
