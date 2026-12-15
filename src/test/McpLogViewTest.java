// @file_purpose Tests of the TUI MCP log view (ticket 1966): fake event stream (snapshot plus live, bounded history, follow newest, Ctrl+F, selection pauses, filter by tool/client/text/status, detail panel), no secret in list or detail pane, a real HTTP MCP call appears within a second with tool name and duration, headless F4 run
// @keywords McpLogViewTest McpLogView EventBus McpCall publishMcpCall follow Ctrl+F filter tool: is:error detail panel response redacted bearer token api key HTTP MCP within a second durationMs ExternalTerminal
import lynxindex.*;
import lynxindex.tui.*;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class McpLogViewTest {

    private static final String TOKEN = "mcp-log-view-1966-TOKEN-xyz";
    private static final String API_KEY = "sk-ant-api-key-1966-SECRET";

    @TempDir
    Path tempDir;

    private EventBus bus;
    private McpLogView view;
    private LynxIndexCLI cli;
    private LynxIndexHttpMcpServer server;
    private TuiHarness h;

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
        if (view != null) view.close();
        if (bus != null) bus.close();
        if (server != null) server.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private static KeyEvent key(KeyAction a) {
        return new KeyEvent(a, "");
    }

    private static void type(View v, String text) {
        for (int i = 0; i < text.length(); i++) v.onKey(new KeyEvent(KeyAction.CHAR, String.valueOf(text.charAt(i))));
    }

    private static void clear(View v, int n) {
        for (int i = 0; i < n; i++) v.onKey(key(KeyAction.BACKSPACE));
    }

    private static String plain(List<AttributedString> lines) {
        StringBuilder sb = new StringBuilder();
        for (AttributedString l : lines) sb.append(l.toString()).append('\n');
        return sb.toString();
    }

    private void call(String client, String tool, String args, long ms, boolean ok, String error, String response) {
        bus.publishMcpCall(Instant.now(), client, tool, args, ms, ok, error, response);
    }

    // ================================================================== fake event stream

    @Test
    void snapshotThenLive_boundedHistory_andFollowNewest() {
        bus = new EventBus();
        call("claude-code/2.1 (127.0.0.1)", "search", "query=\"kmalloc\"", 12, true, null, "3 results");
        call("opencode/0.9 (192.0.2.2)", "find_files", "name=\"Kconfig\"", 250, true, null, "Kconfig");
        view = new McpLogView(bus, 5);
        assertEquals(2, view.entries().size(), "the bus's ring buffer fills the list");

        for (int i = 0; i < 6; i++) call(null, "read_file_lines", "path=\"f" + i + "\"", 3000 + i, true, null, "x");
        TuiHarness.await(() -> view.entries().size() == 5 && "path=\"f5\"".equals(view.entries().get(4).argsSummary()), "live events moved in");
        List<EventBus.McpCall> e = view.entries();
        assertEquals("path=\"f5\"", e.get(4).argsSummary(), "newest last");
        assertEquals("path=\"f1\"", e.get(0).argsSummary(), "bounded: the oldest calls are dropped");

        assertTrue(view.isFollowing());
        assertEquals("path=\"f5\"", view.selected().argsSummary(), "following selects the newest");
        String screen = plain(view.render(120, 14));
        for (String col : List.of("TIME", "CLIENT", "TOOL", "ARGS", "MS", "STATUS")) assertTrue(screen.contains(col), screen);
        assertTrue(screen.contains("5 calls") && screen.contains("following newest"), screen);
        assertTrue(screen.contains("3005") && screen.contains("✔ ok"), screen);
        assertTrue(screen.contains("older dropped"), screen);

        // Up pauses on a call; new calls do not move the selection, a marker counts them
        view.onKey(key(KeyAction.UP));
        assertFalse(view.isFollowing());
        assertEquals("path=\"f4\"", view.selected().argsSummary());
        call(null, "version", "", 1, true, null, "2.9.0");
        TuiHarness.await(() -> view.onTick(), "live");
        assertEquals("path=\"f4\"", view.selected().argsSummary(), "paused: the selection stays");
        screen = plain(view.render(120, 14));
        assertTrue(screen.contains("paused") && screen.contains("1 new call"), screen);

        // Ctrl+F follows again
        view.onKey(key(KeyAction.CTRL_F));
        assertTrue(view.isFollowing());
        assertEquals("version", view.selected().tool());
        // Ctrl+F pauses on the newest; Down at the end follows again
        view.onKey(key(KeyAction.CTRL_F));
        assertFalse(view.isFollowing());
        view.onKey(key(KeyAction.UP));
        view.onKey(key(KeyAction.DOWN));
        assertTrue(view.isFollowing(), "moving down onto the newest call follows again");
    }

    @Test
    void filterByToolClientTextAndStatus() {
        bus = new EventBus();
        call("claude-code/2.1 (127.0.0.1)", "search", "query=\"spin_lock\"", 12, true, null, "hits");
        call("opencode/0.9 (192.0.2.2)", "search", "query=\"mutex\"", 40, true, null, "hits");
        call("opencode/0.9 (192.0.2.2)", "find_files", "name=\"Makefile\"", 5, true, null, "Makefile");
        call("tester/1 (127.0.0.1)", "no_such_tool", "", 1, false, "Error: Unknown tool: no_such_tool", "Error: Unknown tool");
        view = new McpLogView(bus);

        type(view, "tool:search");
        assertEquals(2, view.visible().size());
        clear(view, 11);
        type(view, "client:opencode");
        assertEquals(2, view.visible().size());
        type(view, " mutex");
        assertEquals(1, view.visible().size());
        assertEquals("query=\"mutex\"", view.visible().get(0).argsSummary());
        clear(view, 30);
        type(view, "is:error");
        assertEquals(List.of("no_such_tool"), view.visible().stream().map(EventBus.McpCall::tool).toList());
        String screen = plain(view.render(120, 12));
        assertTrue(screen.contains("1 of 4 calls") && screen.contains("1 error"), screen);
        assertTrue(screen.contains("✘ error"), screen);
        clear(view, 8);
        type(view, "nothing-matches-this");
        assertTrue(plain(view.render(120, 12)).contains("No call matches the filter"));
        assertNull(view.selected());
        view.onKey(key(KeyAction.ENTER));
        assertFalse(view.detailsOpen());

        assertEquals("claude-code@127.0.0.1", McpLogView.shortClient("claude-code/2.1 (127.0.0.1)"));
        assertEquals("-", McpLogView.shortClient(null));
        assertEquals("192.0.2.2", McpLogView.shortClient("(192.0.2.2)"));
    }

    @Test
    void detailPanel_showsRequestAndResponseSummary() {
        bus = new EventBus();
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 200; i++) big.append("line ").append(i).append(" of the result\n");
        call("claude-code/2.1 (127.0.0.1)", "read_file_lines", "path=\"kernel/sched/core.c\" max_lines=200", 87, true, null, big.toString());
        view = new McpLogView(bus);
        view.onKey(key(KeyAction.ENTER));
        assertTrue(view.detailsOpen());
        String screen = plain(view.render(120, 30));
        assertTrue(screen.contains("call read_file_lines"), screen);
        assertTrue(screen.contains("claude-code/2.1 (127.0.0.1)"), "full client in the panel: " + screen);
        assertTrue(screen.contains("path=\"kernel/sched/core.c\" max_lines=200"), screen);
        assertTrue(screen.contains("duration 87 ms"), screen);
        assertTrue(screen.contains(big.length() + " chars, first " + EventBus.MAX_RESPONSE + " shown"), screen);
        assertTrue(screen.contains("line 0 of the result"), screen);
        assertFalse(screen.contains("line 150 of the result"), "the response is truncated: " + screen);
        assertTrue(screen.contains("TIME"), "the table stays above the panel");
        view.onKey(key(KeyAction.ESC));
        assertFalse(view.detailsOpen());

        List<AttributedString> small = view.render(80, 19);
        view.onKey(key(KeyAction.ENTER));
        small = view.render(80, 19);
        assertEquals(19, small.size());
        for (AttributedString l : small) assertTrue(l.columnLength() <= 80, l.toString());
    }

    @Test
    void secretsNeverAppearInListOrDetailPane() {
        bus = new EventBus();
        bus.registerSecret(TOKEN);
        bus.registerSecret(API_KEY);
        call("curl/8 Bearer " + TOKEN, "search", "query=\"" + TOKEN + "\" api_key=\"" + API_KEY + "\"", 3, false,
            "Error: bad token " + TOKEN, "Authorization: Bearer " + TOKEN + "\nkey " + API_KEY + "\n");
        view = new McpLogView(bus);
        // also an args summary built by the server from JSON: credential-named args are hidden
        bus.publishMcpCall(Instant.now(), null, "find_files",
            EventBus.summarizeArgs(new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("name", "x").put("auth_token", "plain-secret-value-1966")), 1, true, null, "ok");
        TuiHarness.await(() -> view.onTick(), "live");
        StringBuilder all = new StringBuilder();
        for (int w : new int[] {60, 80, 120, 200}) {
            all.append(plain(view.render(w, 30)));
            view.onKey(key(KeyAction.ENTER));
            all.append(plain(view.render(w, 30)));
            view.onKey(key(KeyAction.UP));
            all.append(plain(view.render(w, 30)));
            view.onKey(key(KeyAction.ESC));
            view.onKey(key(KeyAction.CTRL_F));
        }
        String s = all.toString();
        assertFalse(s.contains(TOKEN), s);
        assertFalse(s.contains(API_KEY), s);
        assertFalse(s.contains("plain-secret-value-1966"), s);
        assertTrue(s.contains(EventBus.REDACTED), "redaction is visible");
    }

    // ================================================================== real HTTP MCP

    private void startServer() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1";
        cli.getConfig().mcp_http_enabled = "True";
        cli.getConfig().mcp_http_bind_address = "127.0.0.1";
        cli.getConfig().mcp_http_auth_token = TOKEN;
        cli.setConsole(new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), false));
        server = new LynxIndexHttpMcpServer(cli);
        int port = server.start(0);
        this.port = port;
    }

    private int port;

    private HttpResponse<String> post(String tool, String argsJson) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + tool + "\",\"arguments\":" + argsJson + "}}";
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + TOKEN)
            .header("User-Agent", "mcp-log-test/1.0")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return HttpClient.newHttpClient().send(r, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void realHttpCall_appearsWithinASecond_withToolAndDuration() throws Exception {
        startServer();
        view = new McpLogView(cli.getEventBus());
        long t0 = System.nanoTime();
        HttpResponse<String> resp = post("find_files", "{\"name\":\"needle " + TOKEN + "\"}");
        long clientMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertEquals(200, resp.statusCode(), resp.body());
        long answered = System.nanoTime();
        TestWait.waitUntil("the call is in the log", () -> { view.onTick(); return !view.entries().isEmpty(); }, 1, 2);
        assertEquals(1, view.entries().size(), "the call is in the log within a second");
        EventBus.McpCall c = view.entries().get(0);
        assertEquals("find_files", c.tool());
        assertTrue(c.durationMs() >= 0 && c.durationMs() <= clientMs, c.durationMs() + " vs client " + clientMs);
        assertTrue(c.ok(), c.toString());
        assertTrue(c.responseChars() > 0, "the response size is recorded");

        String screen = plain(view.render(140, 12));
        String row = screen.lines().filter(l -> l.contains("find_files")).findFirst().orElseThrow(() -> new AssertionError(screen));
        assertTrue(row.contains("mcp-log-test@127.0.0.1"), row);
        assertTrue(row.contains(" " + c.durationMs() + " "), "duration column: " + row);
        view.onKey(key(KeyAction.ENTER));
        String details = plain(view.render(140, 30));
        assertTrue(details.contains("mcp-log-test/1.0 (127.0.0.1)"), details);
        assertFalse(screen.contains(TOKEN) || details.contains(TOKEN), "the bearer token never appears");

        // an unknown tool is an error row
        post("no_such_tool", "{}");
        TuiHarness.await(() -> {
            view.onTick();
            return view.entries().size() == 2;
        }, "error call");
        assertFalse(view.entries().get(1).ok());
    }

    @Test
    void headless_f4ShowsLiveCalls() throws Exception {
        bus = new EventBus();
        view = new McpLogView(bus);
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        o.views = Map.of(ViewId.MCP_LOG, view);
        h = new TuiHarness(120, 35, o);
        h.send("\033OS"); // F4
        h.awaitView(ViewId.MCP_LOG);
        h.awaitFrame(s -> s.contains("No MCP tool calls yet"), "empty log");
        call("claude-code/2.1 (127.0.0.1)", "search", "query=\"rcu\"", 42, true, null, "hits");
        h.awaitFrame(s -> s.contains("search") && s.contains("query=\"rcu\"") && s.contains("1 call"), "live row");
        h.send("tool:sea");
        h.awaitFrame(s -> s.contains("1 of 1 call") && s.contains("> tool:sea"), "filter");
        h.send("\r");
        h.awaitFrame(s -> s.contains("call search") && s.contains("duration 42 ms"), "details");
        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
    }
}
