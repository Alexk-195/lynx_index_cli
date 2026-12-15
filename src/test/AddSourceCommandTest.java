// @file_purpose Tests for add_source: creates a new source, refuses an existing name, validates the directory
// @keywords add_source srcDir projects findByName listFilesByProject walk Files
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code add_source} is the named entry point for indexing a directory that is not in the
 * database yet — the same walk {@code refresh --dir} performs, with the guard rails that make
 * the intent explicit: both arguments required, and an already-indexed name refused.
 */
@org.junit.jupiter.api.Tag("slow")
public class AddSourceCommandTest {

    @TempDir
    Path tempDir;

    /** Source files live in their own directory so the DB file is not walked. */
    private Path srcDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Projects projects;
    private Nodes nodes;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        projects = new Projects(Database.getConnection());
        nodes = new Nodes(Database.getConnection());

        baos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);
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
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private void writeFile(String name, String content) throws Exception {
        Files.writeString(srcDir.resolve(name), content);
    }

    private static String body() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("// line ").append(i).append(" of indexed content\n");
        return sb.toString();
    }

    @Test
    void addSource_newName_createsSourceAndIndexesFiles() throws Exception {
        writeFile("a.c", body());
        writeFile("b.c", body());

        String out = run("add_source", srcDir.toString(), "--source", "alpha");

        assertEquals(0, cli.getExitCode(), "A new source must succeed. Got: " + out);
        Projects.Entry proj = projects.findByName("alpha");
        assertNotNull(proj, "The source must exist after add_source. Got: " + out);
        assertEquals(srcDir.toString(), proj.path(), "The directory must be stored as the source root");
        assertEquals(2, nodes.listFilesByProject(proj.id()).size(), "Both files must be indexed");
        assertTrue(out.contains("added=2"), "Must report the indexed files. Got: " + out);
        assertTrue(out.contains("refresh --source alpha"),
            "Must point at the command that updates it later. Got: " + out);
    }

    @Test
    void addSource_existingName_isRefusedAndChangesNothing() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "alpha");
        long before = projects.findByName("alpha").id();

        // A second file would be picked up by a reconcile — it must NOT be, since the command
        // has to refuse the existing name rather than quietly refreshing it.
        writeFile("b.c", body());
        String out = run("add_source", srcDir.toString(), "--source", "alpha");

        assertEquals(1, cli.getExitCode(), "An existing name must fail. Got: " + out);
        assertTrue(out.contains("already exists"), "Must say the source exists. Got: " + out);
        assertTrue(out.contains("refresh --source alpha"),
            "Must name the command to use instead. Got: " + out);
        assertEquals(before, projects.findByName("alpha").id(), "The source must be untouched");
        assertEquals(1, nodes.listFilesByProject(before).size(),
            "The refused call must not have indexed the new file. Got: " + out);
    }

    @Test
    void addSource_missingDirectory_failsWithoutCreatingSource() throws Exception {
        String out = run("add_source", tempDir.resolve("nope").toString(), "--source", "ghost");

        assertEquals(1, cli.getExitCode(), "A missing directory must fail. Got: " + out);
        assertTrue(out.contains("Not a directory"), "Must report the bad directory. Got: " + out);
        assertNull(projects.findByName("ghost"), "No source may be created on failure");
    }

    @Test
    void addSource_thenRefreshWithoutDir_usesStoredRoot() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "alpha");

        writeFile("b.c", body());
        String out = run("refresh", "--source", "alpha");

        assertTrue(out.contains("added=1"),
            "refresh must find the new file via the stored root, with no --dir. Got: " + out);
        assertEquals(2, nodes.listFilesByProject(projects.findByName("alpha").id()).size());
    }

    /** The old path must keep working: refresh --dir on an unknown source still creates it. */
    @Test
    void refreshWithDir_unknownSource_stillCreatesIt() throws Exception {
        writeFile("a.c", body());

        String out = run("refresh", "--dir", srcDir.toString(), "--source", "viaRefresh");

        assertNotNull(projects.findByName("viaRefresh"),
            "refresh --dir must still create a missing source. Got: " + out);
        assertTrue(out.contains("added=1"), "Must index the file. Got: " + out);
    }

    @Test
    void addSource_withDescription_storesIt() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "alpha", "--description", "Kernel sources");

        assertEquals("Kernel sources", projects.findDescription("alpha"));
    }

    @Test
    void addSource_withoutDescription_leavesItNull() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "alpha");

        assertNull(projects.findDescription("alpha"));
    }

    @Test
    void addSource_descriptionOver300_isRejectedAndNothingIndexed() throws Exception {
        writeFile("a.c", body());
        String out = run("add_source", srcDir.toString(), "--source", "alpha",
            "--description", "x".repeat(301));

        assertEquals(1, cli.getExitCode(), "Over-long description must fail. Got: " + out);
        assertTrue(out.contains("too long") && out.contains("300"), "Must explain the cap. Got: " + out);
        assertNull(projects.findByName("alpha"), "Nothing may be indexed");
    }

    @Test
    void addSource_description300_isAccepted() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "alpha", "--description", "x".repeat(300));

        assertEquals(300, projects.findDescription("alpha").length());
    }

    // ---- Ticket 2320: --skip_index registers the source without indexing it ----

    @Test
    void skipIndex_registersSourceOnly_noNodesStoredLimitAndDescription() throws Exception {
        writeFile("a.c", body());
        String out = run("add_source", srcDir.toString(), "--source", "lazy", "--skip_index", "true",
            "--max_file_kb", "2048", "--description", "Later");

        assertEquals(0, cli.getExitCode(), "Must succeed. Got: " + out);
        Projects.Entry p = projects.findByName("lazy");
        assertNotNull(p);
        assertEquals(srcDir.toString(), p.path());
        assertEquals(2048, projects.findMaxFileKb("lazy"));
        assertEquals("Later", projects.findDescription("lazy"));
        assertEquals(0, nodes.listFilesByProject(p.id()).size(), "No file node may be written");
        assertEquals(0, projects.countFilesAndChunks(p.id())[1], "No chunks may be written");
        assertTrue(out.contains("nothing was indexed") && out.contains("refresh --source lazy"),
            "Output must say nothing was indexed and name the next step. Got: " + out);
    }

    @Test
    void skipIndex_keepsGuards() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "lazy", "--skip_index", "true");

        run("add_source", srcDir.toString(), "--source", "lazy", "--skip_index", "true");
        assertEquals(1, cli.getExitCode(), "Existing name must be refused");

        run("add_source", tempDir.resolve("nope").toString(), "--source", "other", "--skip_index", "true");
        assertEquals(1, cli.getExitCode(), "Missing dir must be refused");
        assertNull(projects.findByName("other"));

        run("add_source", srcDir.toString(), "--source", "long", "--skip_index", "true",
            "--description", "x".repeat(301));
        assertEquals(1, cli.getExitCode(), "Long description must be refused");
        assertNull(projects.findByName("long"));
    }

    @Test
    void skipIndex_thenRefresh_indexesAndReusesStoredLimit() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "lazy", "--skip_index", "true", "--max_file_kb", "1024");

        String list = run("list_sources", "--detailed");
        assertTrue(list.contains("lazy"), "Empty source must be listed. Got: " + list);
        assertEquals(0, cli.getExitCode());

        String out = run("refresh", "--source", "lazy");
        assertTrue(out.contains("added=1"), "refresh must index the registered source. Got: " + out);
        assertEquals(1024, projects.findMaxFileKb("lazy"));
        assertEquals(1, nodes.listFilesByProject(projects.findByName("lazy").id()).size());
    }

    @Test
    void skipIndex_neverIndexedSource_statusAndVerifyDoNotFail() throws Exception {
        writeFile("a.c", body());
        run("add_source", srcDir.toString(), "--source", "lazy", "--skip_index", "true");

        String st = run("status");
        assertEquals(0, cli.getExitCode(), "status must cope. Got: " + st);
        String v = run("verify", "--source", "lazy");
        assertFalse(v.contains("Exception"), "verify must cope. Got: " + v);
    }
}
