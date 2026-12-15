// @file_purpose Tests for SetSummaryCommand: single set+read-back, bulk set, overwrite, clear, unknown-path error, --text/--file parity; pure SQLite in-memory, no Meili
// @keywords set_summary --text --file --bulk summary-clear TSV JSON mutual-exclusion bulk-load
import lynxindex.*;
import lynxindex.commands.SetSummaryCommand;
import lynxindex.commands.SummaryCommand;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

public class SetSummaryCommandTest {

    @TempDir
    Path tempDir;

    private Connection conn;
    private Nodes nodes;
    private Projects projects;
    private LynxIndexCLI cli;
    private ByteArrayOutputStream baos;

    @BeforeEach
    void setUp() throws Exception {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        DatabaseSchema.initializeSchema(conn);
        nodes    = new Nodes(conn);
        projects = new Projects(conn);

        // Wire the Database singleton to our in-memory connection via a file-backed copy
        // using the same pattern as IndexFileCommandTest but with a temp DB path.
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        // Replace the singleton connection with our in-memory one for direct DAO use.
        // The CLI commands go through Database.getConnection(), so we use the file DB.
        // For direct DAO assertions we need the same connection — obtain it from Database.
        conn = Database.getConnection();
        nodes    = new Nodes(conn);
        projects = new Projects(conn);

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        // ticket 3100: both commands are disabled in the def (commented out); registered directly to keep the coverage
        cli.getCommandRegistry().register(new SetSummaryCommand(), CommandLane.EXCLUSIVE);
        cli.getCommandRegistry().register(new SummaryCommand(), CommandLane.READ);
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    /** Creates a project + root dir node, then a file node; returns the file's node path. */
    private String insertFileNode(String source, String filename) throws Exception {
        String nodePath = source + "/" + filename;
        long projectId = projects.ensureProject(source, "/tmp/" + source).id();
        nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, nodePath, null, null);
        return nodePath;
    }

    // -------------------------------------------------------------------------
    // Single set + read-back
    // -------------------------------------------------------------------------

    @Test
    void setSummary_text_storesAndReadBack() throws Exception {
        String path = insertFileNode("myproj", "foo.c");
        String out = run("set_summary", path, "--text", "Handles TCP connections.");
        assertFalse(out.contains("Error"), "Expected no error, got: " + out);
        assertTrue(out.contains("Set summary"), "Expected confirmation, got: " + out);

        Nodes.Entry node = nodes.findByPath(path);
        assertNotNull(node);
        assertEquals("Handles TCP connections.", node.summary());
    }

    @Test
    void setSummary_file_storesAndReadBack() throws Exception {
        String path = insertFileNode("myproj", "bar.c");
        Path summaryFile = tempDir.resolve("bar_summary.txt");
        Files.writeString(summaryFile, "Parses HTTP headers.");

        String out = run("set_summary", path, "--file", summaryFile.toString());
        assertFalse(out.contains("Error"), "Expected no error, got: " + out);

        Nodes.Entry node = nodes.findByPath(path);
        assertNotNull(node);
        assertEquals("Parses HTTP headers.", node.summary());
    }

    // -------------------------------------------------------------------------
    // --text / --file parity: both set the same value
    // -------------------------------------------------------------------------

    @Test
    void text_and_file_parity() throws Exception {
        String pathA = insertFileNode("parity", "a.c");
        String pathB = insertFileNode("parity", "b.c");
        String summaryContent = "Does the same thing.";
        Path summaryFile = tempDir.resolve("parity.txt");
        Files.writeString(summaryFile, summaryContent);

        run("set_summary", pathA, "--text", summaryContent);
        run("set_summary", pathB, "--file", summaryFile.toString());

        assertEquals(nodes.findByPath(pathA).summary(), nodes.findByPath(pathB).summary());
    }

    // -------------------------------------------------------------------------
    // Overwrite is idempotent
    // -------------------------------------------------------------------------

    @Test
    void setSummary_overwrite_replacesOldValue() throws Exception {
        String path = insertFileNode("over", "x.c");
        run("set_summary", path, "--text", "First summary.");
        run("set_summary", path, "--text", "Second summary.");

        Nodes.Entry node = nodes.findByPath(path);
        assertEquals("Second summary.", node.summary());
    }

    // -------------------------------------------------------------------------
    // Clear: empty/blank text → NULL
    // -------------------------------------------------------------------------

    @Test
    void setSummary_emptyText_clearsToNull() throws Exception {
        String path = insertFileNode("clr", "y.c");
        run("set_summary", path, "--text", "Something.");
        String out = run("set_summary", path, "--text", "");
        assertTrue(out.contains("Cleared"), "Expected 'Cleared' in output, got: " + out);

        Nodes.Entry node = nodes.findByPath(path);
        assertNull(node.summary(), "Expected null after clearing with empty text");
    }

    @Test
    void setSummary_blankText_clearsToNull() throws Exception {
        String path = insertFileNode("clr2", "z.c");
        run("set_summary", path, "--text", "Something.");
        run("set_summary", path, "--text", "   ");

        Nodes.Entry node = nodes.findByPath(path);
        assertNull(node.summary(), "Expected null after clearing with blank text");
    }

    @Test
    void setSummary_emptyFile_clearsToNull() throws Exception {
        String path = insertFileNode("clr3", "w.c");
        run("set_summary", path, "--text", "Something.");
        Path empty = tempDir.resolve("empty.txt");
        Files.writeString(empty, "");
        run("set_summary", path, "--file", empty.toString());

        Nodes.Entry node = nodes.findByPath(path);
        assertNull(node.summary(), "Expected null after --file with empty file");
    }

    // -------------------------------------------------------------------------
    // Unknown path: clean error (no stack trace)
    // -------------------------------------------------------------------------

    @Test
    void setSummary_unknownPath_printsCleanError() {
        String out = run("set_summary", "ghost/project/missing.c", "--text", "whatever");
        assertTrue(out.contains("Unknown path"), "Expected 'Unknown path' error, got: " + out);
        assertFalse(out.contains("Exception"), "Error should not contain stack trace");
        assertFalse(out.contains("at lynx"), "Error should not contain stack trace");
    }

    // -------------------------------------------------------------------------
    // Missing input errors
    // -------------------------------------------------------------------------

    @Test
    void setSummary_noFlags_printsUsageError() throws Exception {
        String path = insertFileNode("err", "a.c");
        String out = run("set_summary", path);
        assertTrue(out.contains("--text") || out.contains("--file") || out.contains("required"),
            "Expected usage error about missing flags, got: " + out);
    }

    @Test
    void setSummary_bothFlags_printsError() throws Exception {
        String path = insertFileNode("err2", "b.c");
        Path f = tempDir.resolve("f.txt");
        Files.writeString(f, "summary");
        String out = run("set_summary", path, "--text", "inline", "--file", f.toString());
        assertTrue(out.contains("either") || out.contains("not both") || out.contains("Error"),
            "Expected mutual-exclusion error, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Bulk set
    // -------------------------------------------------------------------------

    @Test
    void bulk_tsv_setsAllKnownPaths() throws Exception {
        String pA = insertFileNode("bulk", "a.c");
        String pB = insertFileNode("bulk", "b.c");
        Path sidecar = tempDir.resolve("bulk.tsv");
        Files.writeString(sidecar, pA + "\tSummary A\n" + pB + "\tSummary B\n");

        String out = run("set_summary", "--bulk", sidecar.toString());
        assertTrue(out.contains("set=2"), "Expected set=2, got: " + out);
        assertTrue(out.contains("skipped-unknown-path=0"), "Expected skipped=0, got: " + out);

        assertEquals("Summary A", nodes.findByPath(pA).summary());
        assertEquals("Summary B", nodes.findByPath(pB).summary());
    }

    @Test
    void bulk_tsv_skipsUnknownPaths() throws Exception {
        String pA = insertFileNode("skip", "known.c");
        Path sidecar = tempDir.resolve("skip.tsv");
        Files.writeString(sidecar, pA + "\tValid summary\n" + "skip/ghost.c\tNot found\n");

        String out = run("set_summary", "--bulk", sidecar.toString());
        assertTrue(out.contains("set=1"), "Expected set=1, got: " + out);
        assertTrue(out.contains("skipped-unknown-path=1"), "Expected skipped=1, got: " + out);
    }

    @Test
    void bulk_json_setsAllKnownPaths() throws Exception {
        String pA = insertFileNode("json", "a.c");
        String pB = insertFileNode("json", "b.c");
        Path sidecar = tempDir.resolve("bulk.json");
        Files.writeString(sidecar, "{\"" + pA + "\": \"JSON summary A\", \"" + pB + "\": \"JSON summary B\"}");

        String out = run("set_summary", "--bulk", sidecar.toString());
        assertTrue(out.contains("set=2"), "Expected set=2, got: " + out);

        assertEquals("JSON summary A", nodes.findByPath(pA).summary());
        assertEquals("JSON summary B", nodes.findByPath(pB).summary());
    }

    // -------------------------------------------------------------------------
    // End-to-end: set_summary then summary command returns the text
    // -------------------------------------------------------------------------

    @Test
    void endToEnd_summaryCommandReturnsIngestedText() throws Exception {
        String path = insertFileNode("e2e", "main.c");
        run("set_summary", path, "--text", "Entry point for the kernel.");

        baos.reset();
        cli.initializeArgs(new String[]{"summary", path});
        cli.runNonInteractive();
        String summaryOut = baos.toString();

        assertTrue(summaryOut.contains("Entry point for the kernel."),
            "summary command should return ingested text. Got: " + summaryOut);
    }
}
