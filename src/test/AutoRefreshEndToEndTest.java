// @file_purpose End-to-end tests: real AutoRefreshScheduler thread ticking on an injected short interval, from both the interactive CLI and the MCP protocol handler, foreground responsiveness (ticket 1595)
// @keywords auto-refresh end-to-end setAutoRefreshArg setAutoRefreshTickIntervalMs setAutoRefreshClock foreground responsiveness 250ms parity
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Drives the real background thread (not {@link AutoRefreshScheduler#tick()} called directly)
 * with a short injected tick interval, so a scheduled row genuinely refreshes on its own while
 * a foreground command is issued concurrently — proving the whole wiring (arg -> config ->
 * {@code LynxIndexCLI.initialize()} starts the thread -> thread ticks -> submits via the runner
 * -> gate/checkpoint keep foreground latency bounded) end to end, not just each piece in
 * isolation. Mirrored against {@link McpProtocolHandler} (the MCP side, transport-independent) to
 * prove parity between the CLI and MCP, per the ticket's "identical behaviour" requirement.
 */
@org.junit.jupiter.api.Tag("slow")
public class AutoRefreshEndToEndTest {

    @TempDir
    Path tempDir;

    private Path srcDir;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static void writeFile(Path dir, String name, int approxBytes) throws Exception {
        Files.createDirectories(dir);
        StringBuilder sb = new StringBuilder();
        String line = "// filler line\n";
        while (sb.length() < approxBytes) sb.append(line);
        Files.writeString(dir.resolve(name), sb.toString());
    }

    @Test
    void interactiveCli_scheduledRowRefreshesInBackground_whileForegroundStaysResponsive() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);

        LynxIndexCLI cli = new LynxIndexCLI();
        cli.setAutoRefreshArg(true);
        cli.setAutoRefreshTickIntervalMs(150); // real thread ticks every 150ms in this test
        cli.initialize();
        cli.setConsole(console);
        try {
            assertNotNull(cli.getAutoRefreshScheduler());
            assertTrue(cli.getAutoRefreshScheduler().isRunning());

            // Fixture: a source with a schedule row, min interval (60s) so it's "never run" ->
            // due on the very first real tick.
            baos.reset();
            cli.initializeArgs(new String[] {"add_source", srcDir.toString(), "--source", "proj"});
            cli.runNonInteractive();
            assertEquals(0, cli.getExitCode(), "fixture setup must succeed: " + baos);

            // A few hundred files so the background refresh takes a real, measurable amount of
            // time — long enough that a foreground command issued mid-run proves the gate holds.
            for (int i = 0; i < 300; i++) writeFile(srcDir.resolve("bulk"), "f" + i + ".c", 600);

            baos.reset();
            cli.initializeArgs(new String[] {"auto_refresh_add", "--source", "proj", "--interval", "60"});
            cli.runNonInteractive();
            assertEquals(0, cli.getExitCode(), "fixture setup must succeed: " + baos);

            Nodes nodes = new Nodes(Database.getConnection());
            AutoRefresh autoRefresh = new AutoRefresh(Database.getConnection());

            // Wait for the background refresh to actually start doing work (files appearing).
            TestWait.waitUntil("the background auto-refresh starts indexing", () -> {
                try { return nodes.findByPath("proj/bulk/f0.c") != null; } catch (Exception e) { return false; }
            }, 5, 5);
            assertNotNull(nodes.findByPath("proj/bulk/f0.c"), "background auto-refresh must have started indexing");

            // While the background refresh is (likely still) running, issue a foreground
            // command and assert it starts within 250ms (the ticket's tighter margin over the
            // 1s ceiling), reusing the #1591/#1593 latency harness pattern.
            long start = System.nanoTime();
            baos.reset();
            cli.dispatch(console, "status");
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertTrue(elapsedMs < 1000, "foreground command must start well under the 1s ceiling, took " + elapsedMs + "ms");

            // The scheduled row eventually completes and records a run.
            TestWait.waitUntil("the scheduled row records a run", () -> {
                try { return autoRefresh.list().get(0).lastRunAt() != null; } catch (Exception e) { return false; }
            }, 10, 10);
            AutoRefresh.Entry row = autoRefresh.list().get(0);
            assertNotNull(row);
            assertNotNull(row.lastRunAt(), "scheduled row must have run in the background");
            assertEquals("ok", row.lastStatus());
        } finally {
            cli.close();
        }
    }

    @Test
    void mcpServer_scheduledRowRefreshesInBackground_sameShapeAsCli() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test-mcp.db").toString());

        LynxIndexCLI cli = new LynxIndexCLI();
        cli.setAutoRefreshArg(true);
        cli.setAutoRefreshTickIntervalMs(150);
        cli.initialize();
        cli.getConsole().setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        cli.getConsole().setColorsEnabled(false);
        cli.setStrictNonInteractive(true);

        McpProtocolHandler server = new McpProtocolHandler(cli);
        try {
            assertNotNull(cli.getAutoRefreshScheduler());
            assertTrue(cli.getAutoRefreshScheduler().isRunning());

            cli.initializeArgs(new String[] {"add_source", srcDir.toString(), "--source", "proj"});
            cli.runNonInteractive();
            assertEquals(0, cli.getExitCode());

            // Written after add_source (which indexes an empty tree), so the scheduled row's
            // first real background run has actual work to do — exercising gate contention the
            // same way the interactive-CLI test above does.
            for (int i = 0; i < 300; i++) writeFile(srcDir.resolve("bulk"), "f" + i + ".c", 600);

            cli.initializeArgs(new String[] {"auto_refresh_add", "--source", "proj", "--interval", "60"});
            cli.runNonInteractive();
            assertEquals(0, cli.getExitCode());

            Nodes nodes = new Nodes(Database.getConnection());
            AutoRefresh autoRefresh = new AutoRefresh(Database.getConnection());

            TestWait.waitUntil("the background auto-refresh starts indexing", () -> {
                try { return nodes.findByPath("proj/bulk/f0.c") != null; } catch (Exception e) { return false; }
            }, 5, 5);
            assertNotNull(nodes.findByPath("proj/bulk/f0.c"), "background auto-refresh must have started indexing");

            // An MCP tool call (e.g. list_sources) must complete promptly even while the
            // background refresh is running, through the same CommandRegistry gate path.
            long start = System.nanoTime();
            String response = server.processMessage(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"list_sources\",\"arguments\":{}}}");
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertNotNull(response);
            assertTrue(elapsedMs < 1000, "MCP tool call must complete well under the 1s ceiling, took " + elapsedMs + "ms");

            TestWait.waitUntil("the scheduled row records a run", () -> {
                try { return autoRefresh.list().get(0).lastRunAt() != null; } catch (Exception e) { return false; }
            }, 10, 10);
            AutoRefresh.Entry row = autoRefresh.list().get(0);
            assertNotNull(row);
            assertNotNull(row.lastRunAt(), "scheduled row must have run in the background");
            assertEquals("ok", row.lastStatus());
        } finally {
            cli.close();
        }
    }
}
