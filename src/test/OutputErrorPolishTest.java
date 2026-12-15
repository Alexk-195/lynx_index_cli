// @file_purpose Tests for ticket 2982: no double Error:/Warning: prefixes, lazy stdin, refresh without --source, help error exit codes, size scope labels, unknown arguments on CLI and MCP
// @keywords printWarning printError double prefix stdin EOF readStdinLine refresh missing source exit code help skill reports compact status instance-wide unknown argument stray token CommandArgsContainer unknownArgumentNote
import com.fasterxml.jackson.databind.JsonNode;
import lynxindex.*;
import lynxindex.refresh.RefreshMeiliSync;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class OutputErrorPolishTest {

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
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString(StandardCharsets.UTF_8);
    }

    // ---- A3: prefixes ----

    @Test
    void plainWarning_hasOneWarningPrefix_andErrorOneErrorPrefix() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ConsoleOutput c = new ConsoleOutput(new PrintStream(b, true), false);
        c.setOutputMode(ConsoleOutput.OutputMode.PLAIN);
        c.printWarning("cannot read x");
        c.printWarning("Warning: already labelled");
        c.printError("boom");
        String[] lines = b.toString().split("\n");
        assertEquals("Warning: cannot read x", lines[0]);
        assertEquals("Warning: already labelled", lines[1]);
        assertEquals("Error: boom", lines[2]);
    }

    @Test
    void sourceCode_hasNoCallSiteWithOwnPrefixInPrintErrorOrWarning() throws Exception {
        try (var files = java.nio.file.Files.walk(Path.of("src/lynxindex"))) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                String text = java.nio.file.Files.readString(f);
                assertFalse(text.contains("printError(\"Warning: ") || text.contains("printError(\"Error: ")
                        || text.contains("printWarning(\"Warning: ") || text.contains("printWarning(\"Error: "),
                    "double prefix in " + f);
            }
        }
    }

    // ---- A5: stdin ----

    @Test
    void getUserInput_atEndOfStdin_returnsDefaultOrNull_andDoesNotCloseStdin() {
        cli.setStdin(new ByteArrayInputStream(new byte[0]));
        PrintStream sysOut = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream()));
        try {
            assertEquals("dflt", cli.getUserInput("q", "dflt"));
            assertNull(cli.getUserInput("q", ""));
            assertNull(cli.getUserInput("q", null));
        } finally {
            System.setOut(sysOut);
        }
    }

    @Test
    void getUserInput_readsLines_andClosingCliKeepsStreamOpen() throws Exception {
        boolean[] closed = {false};
        cli.setStdin(new ByteArrayInputStream("  first \nsecond\n".getBytes(StandardCharsets.UTF_8)) {
            @Override public void close() { closed[0] = true; }
        });
        PrintStream sysOut = System.out;
        System.setOut(new PrintStream(new ByteArrayOutputStream()));
        try {
            assertEquals("first", cli.getUserInput("q", null));
            assertEquals("second", cli.getUserInput("q", null));
            assertNull(cli.getUserInput("q", null));
        } finally {
            System.setOut(sysOut);
        }
        cli.close();
        assertFalse(closed[0], "close() must not close stdin");
        cli = null;
    }

    // ---- A9: refresh without --source ----

    @Test
    void refreshWithoutSource_isErrorWithHint_exitCode1() {
        String out = run("refresh");
        assertTrue(out.contains("refresh needs --source"), out);
        assertTrue(out.contains("refresh_all"), out);
        assertTrue(out.contains("no sources indexed"), out);
        assertEquals(1, cli.getExitCode());
    }

    @Test
    void refreshWithoutSource_hintNamesKnownSources() throws Exception {
        Path dir = tempDir.resolve("s");
        java.nio.file.Files.createDirectory(dir);
        java.nio.file.Files.writeString(dir.resolve("a.c"), "int main(void){return 0;}\n");
        run("refresh", "--dir", dir.toString(), "--source", "alpha");
        String out = run("refresh");
        assertTrue(out.contains("sources: alpha"), out);
        assertEquals(1, cli.getExitCode());
    }

    // ---- A10: help errors ----

    @Test
    void helpSkillAndReports_missingResource_isErrorWithExitCode() {
        // The bundled files exist in the source tree, so only the success path is reachable here:
        // exit code stays 0 and no error text is printed.
        run("help --skill true");
        assertEquals(0, cli.getExitCode());
        run("help --reports true");
        assertEquals(0, cli.getExitCode());
        run("help --topic problems");
        assertEquals(0, cli.getExitCode());
        String src;
        try {
            src = java.nio.file.Files.readString(Path.of("src/lynxindex/commands/HelpCommand.java"));
        } catch (java.io.IOException e) { throw new RuntimeException(e); }
        assertFalse(src.contains("println(\"Error:"), "help errors must use printError");
        assertEquals(4, src.split("cli.setExitCode\\(1\\)", -1).length - 1);
    }

    // ---- A11: size scopes (needs Meilisearch on 7700) ----

    @Test
    void compact_labelsIndexAndInstanceScope() throws Exception {
        MeiliClient meili = MeiliClient.fromConfig(cli.getConfig());
        TestMeili.assumeAvailable(meili.isReachable() && meili.canAuthenticate(), "Meilisearch not available - skipping");
        String idx = cli.getConfig().meili_index_name;
        assumeTrue(idx.startsWith("lynx_test_"), "not a throw-away index: " + idx);
        meili.ensureIndexWithSettings(idx);
        try {
            String out = run("compact");
            assertTrue(out.contains("Index '" + idx + "' compacted: "), out);
            assertTrue(out.contains("Meilisearch instance (all indexes + task queue): file "), out);
            String status = run("status");
            assertTrue(status.contains("instance-wide (all indexes + task queue)"), status);
        } finally {
            try { meili.deleteIndex(idx); } catch (Exception ignored) {}
        }
    }

    // ---- E2: unknown arguments, CLI ----

    @Test
    void cli_unknownFlag_isError_withValidList_exitCode1() {
        String out = run("list_sources", "--detaild", "true");
        assertTrue(out.startsWith("Error: unknown argument '--detaild'") || out.contains("unknown argument '--detaild'"), out);
        assertTrue(out.contains("--detailed"), out);
        assertEquals(1, cli.getExitCode());
    }

    @Test
    void cli_strayTextForCommandWithoutPositional_isError() {
        String out = run("list_sources", "extra");
        assertTrue(out.contains("Unknown command: extra") || out.contains("unexpected argument 'extra'"), out);
        assertEquals(1, cli.getExitCode());
    }

    @Test
    void cli_misspelledFlagAfterQuery_isError_quotedTextIsNot() {
        String out = run("search", "kmalloc", "--limt", "5");
        assertTrue(out.contains("unknown argument '--limt'"), out);
        assertTrue(out.contains("double quotes"), out);
        assertEquals(1, cli.getExitCode());
        out = run("grep", "\"--limt\"");
        assertFalse(out.contains("unknown argument"), out);
    }

    @Test
    void cli_knownArguments_stillWork() {
        String out = run("list_sources", "--detailed", "true");
        assertFalse(out.contains("unknown argument"), out);
        assertEquals(0, cli.getExitCode());
    }

    // ---- E2: unknown arguments, MCP ----

    @Test
    void mcp_unknownArgument_getsOneLineNote_andStillRuns() throws Exception {
        McpProtocolHandler server = new McpProtocolHandler(cli);
        JsonNode r = call(server, "list_sources", "{\"max_results\":5}");
        String text = r.path("content").get(0).path("text").asText();
        assertTrue(text.startsWith("Note: ignored unknown argument 'max_results' (valid: "), text);
        assertTrue(text.split("\n")[0].contains("detailed"), text);
        assertFalse(r.path("isError").asBoolean());
    }

    @Test
    void mcp_knownArguments_noNote_andErrorStaysError() throws Exception {
        McpProtocolHandler server = new McpProtocolHandler(cli);
        String ok = call(server, "list_sources", "{\"detailed\":false}").path("content").get(0).path("text").asText();
        assertFalse(ok.contains("ignored unknown"), ok);
        JsonNode bad = call(server, "read_file_lines", "{\"pth\":\"x\"}");
        assertTrue(bad.path("isError").asBoolean(), "an error must still be flagged with a note present: " + bad);
    }

    private static JsonNode call(McpProtocolHandler server, String tool, String args) throws Exception {
        String msg = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\""
            + tool + "\",\"arguments\":" + args + "}}";
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(server.processMessage(msg)).path("result");
    }
}
