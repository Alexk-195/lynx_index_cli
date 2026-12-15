// @file_purpose Tests for list_sources command: name+description by default, --detailed adds path/revision/recursive/size limit, never counts.
// @keywords list_sources detailed SOURCE DESCRIPTION PATH REVISION RECURSIVE MAX_FILE_KB dispatchStructured
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class ListSourcesCommandTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private Path writeFile(String name, String content) throws Exception {
        Path f = tempDir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    // -------------------------------------------------------------------------
    // Empty database
    // -------------------------------------------------------------------------

    @Test
    void listSources_emptyDb_returnsEmptyMessage() {
        String out = run("list_sources");
        assertTrue(out.toLowerCase().contains("no source"),
            "Empty DB should report no sources. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Single source
    // -------------------------------------------------------------------------

    @Test
    void listSources_singleSource_showsNameAndDescriptionOnly() throws Exception {
        Path f = writeFile("main.c", "int main() { return 0; }");
        run("index_file", f.toString(), "--source", "myproject");

        String out = run("list_sources");
        assertTrue(out.contains("myproject"), "Should show source name. Got: " + out);
        assertTrue(out.toUpperCase().contains("DESCRIPTION"), "Should have DESCRIPTION column. Got: " + out);
        assertFalse(out.contains(tempDir.toString()), "Default must not show the path. Got: " + out);
    }

    @Test
    void listSources_description_shownAndEmptyPrintsDash() throws Exception {
        run("index_file", writeFile("a.c", "int a;").toString(), "--source", "described");
        run("index_file", writeFile("b.c", "int b;").toString(), "--source", "plain");
        run("change_source", "described", "--description", "Kernel sources for testing");

        String out = run("list_sources");
        assertTrue(out.contains("Kernel sources for testing"), "Description must show. Got: " + out);
        assertTrue(out.lines().anyMatch(l -> l.contains("plain") && l.contains("-")),
            "Empty description must print '-'. Got: " + out);
    }

    @Test
    void listSources_detailed_showsPathRevisionRecursiveAndSizeLimit() throws Exception {
        Path f = writeFile("main.c", "int main() { return 0; }");
        run("index_file", f.toString(), "--source", "myproject");

        String out = run("list_sources", "--detailed");
        assertTrue(out.contains("myproject"), "Should show source name. Got: " + out);
        assertTrue(out.contains(tempDir.toString()), "Should show path. Got: " + out);
        String up = out.toUpperCase();
        assertTrue(up.contains("REVISION") && up.contains("RECURSIVE") && up.contains("MAX_FILE_KB"),
            "Should have the extra columns. Got: " + out);
        assertTrue(out.contains("512 (default)"), "NULL size limit prints '512 (default)'. Got: " + out);
    }

    @Test
    void listSources_detailed_sizeLimitNoneAndNumber() throws Exception {
        run("index_file", writeFile("a.c", "int a;").toString(), "--source", "one");
        run("index_file", writeFile("b.c", "int b;").toString(), "--source", "two");
        run("change_source", "one", "--max_file_kb", "0");
        run("change_source", "two", "--max_file_kb", "2048");

        String out = run("list_sources", "--detailed");
        assertTrue(out.lines().anyMatch(l -> l.contains("one") && l.contains("none")), "Got: " + out);
        assertTrue(out.lines().anyMatch(l -> l.contains("two") && l.contains("2048")), "Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Multi-source: all sources appear with correct independent counts
    // -------------------------------------------------------------------------

    @Test
    void listSources_multiSource_allSourcesWithCorrectCounts() throws Exception {
        Path f1 = writeFile("alpha.c", "void alpha1() {} void alpha2() {}");
        Path f2 = writeFile("beta.c",  "void beta1() {}");
        run("index_file", f1.toString(), "--source", "alpha");
        run("index_file", f2.toString(), "--source", "beta");

        String out = run("list_sources");
        assertTrue(out.contains("alpha"), "Should list 'alpha'. Got: " + out);
        assertTrue(out.contains("beta"),  "Should list 'beta'. Got: " + out);
    }

    @Test
    void listSources_multiSource_detailedListsAllSources() throws Exception {
        Path f1a = writeFile("a1.c", "void a1() {}");
        Path f1b = writeFile("a2.c", "void a2() {}");
        Path f2  = writeFile("b1.c", "void b1() {}");
        run("index_file", f1a.toString(), "--source", "sourceA");
        run("index_file", f1b.toString(), "--source", "sourceA");
        run("index_file", f2.toString(),  "--source", "sourceB");

        String out = run("list_sources", "--detailed");
        assertTrue(out.contains("sourceA"), "sourceA should appear. Got: " + out);
        assertTrue(out.contains("sourceB"), "sourceB should appear. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Output format: compact table with expected columns
    // -------------------------------------------------------------------------

    @Test
    void listSources_detailed_hasNoCountColumns() throws Exception {
        Path f = writeFile("foo.c", "void foo() {}");
        run("index_file", f.toString(), "--source", "linux");

        String out = run("list_sources", "--detailed");
        // Header row contains column labels
        assertTrue(out.toUpperCase().contains("SOURCE"),  "Should have SOURCE column. Got: " + out);
        assertFalse(out.toUpperCase().contains("FILES"),  "Counts are dropped. Got: " + out);
        assertFalse(out.toUpperCase().contains("CHUNKS"), "Counts are dropped. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // --detailed gates the extra columns
    // -------------------------------------------------------------------------

    @Test
    void listSources_default_omitsExtraColumns() throws Exception {
        Path f = writeFile("foo.c", "void foo() {}");
        run("index_file", f.toString(), "--source", "linux");

        String out = run("list_sources");
        assertTrue(out.toUpperCase().contains("SOURCE"),   "Should have SOURCE column. Got: " + out);
        assertFalse(out.toUpperCase().contains("PATH"),    "Should NOT have PATH column. Got: " + out);
        assertFalse(out.toUpperCase().contains("FILES"),   "Should NOT have FILES column. Got: " + out);
        assertFalse(out.toUpperCase().contains("CHUNKS"),  "Should NOT have CHUNKS column. Got: " + out);
    }

    @Test
    void listSources_detailedTrue_showsExtraColumns() throws Exception {
        Path f = writeFile("foo.c", "void foo() {}");
        run("index_file", f.toString(), "--source", "linux");

        String out = run("list_sources", "--detailed", "true");
        assertTrue(out.toUpperCase().contains("PATH"),    "Should have PATH column. Got: " + out);
        assertTrue(out.toUpperCase().contains("RECURSIVE"), "Should have RECURSIVE column. Got: " + out);
    }

    @Test
    void listSources_detailedFalse_omitsExtraColumns() throws Exception {
        Path f = writeFile("foo.c", "void foo() {}");
        run("index_file", f.toString(), "--source", "linux");

        String out = run("list_sources", "--detailed", "false");
        assertTrue(out.contains("linux"),                 "Should still list the source. Got: " + out);
        assertFalse(out.toUpperCase().contains("PATH"),   "Should NOT have PATH column. Got: " + out);
    }

    @Test
    void listSources_emptyDb_detailed_returnsEmptyMessage() {
        String out = run("list_sources", "--detailed");
        assertTrue(out.toLowerCase().contains("no source"),
            "Empty DB should report no sources. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // MCP dispatch (via dispatchStructured)
    // -------------------------------------------------------------------------

    @Test
    void listSources_mcpDispatch_recognised() throws Exception {
        Path f = writeFile("net.c", "void net_init() {}");
        run("index_file", f.toString(), "--source", "kernel");

        baos.reset();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput out = new ConsoleOutput(ps, false);
        boolean found = cli.dispatchStructured(out, "list_sources", null, java.util.Map.of());
        assertTrue(found, "dispatchStructured should recognise list_sources");
        String text = baos.toString();
        assertTrue(text.contains("kernel"), "MCP output should list 'kernel'. Got: " + text);
        assertFalse(text.toUpperCase().contains("PATH"),
            "MCP output without detailed should omit the path. Got: " + text);
    }

    @Test
    void listSources_mcpDispatch_detailedFlag_showsExtraColumns() throws Exception {
        Path f = writeFile("net.c", "void net_init() {}");
        run("index_file", f.toString(), "--source", "kernel");

        baos.reset();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput out = new ConsoleOutput(ps, false);
        boolean found = cli.dispatchStructured(out, "list_sources", null,
            java.util.Map.of("detailed", "true"));
        assertTrue(found, "dispatchStructured should recognise list_sources");
        String text = baos.toString();
        assertTrue(text.contains("kernel"), "MCP output should list 'kernel'. Got: " + text);
        assertTrue(text.toUpperCase().contains("PATH") && text.contains(tempDir.toString()),
            "MCP output with detailed=true should show the path. Got: " + text);
        assertFalse(text.toUpperCase().contains("CHUNKS"), "No counts. Got: " + text);
    }
}
