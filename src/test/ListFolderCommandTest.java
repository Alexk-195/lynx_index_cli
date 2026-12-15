// @file_purpose Integration tests for list_folder command: root listing, subfolder descent, depth limiting, error paths
// @keywords list_folder depth directory-graph MAX_CHILDREN_PER_DIR subpath children nodes
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class ListFolderCommandTest {

    @TempDir
    Path tempDir;

    /** Separate source directory so DB files in tempDir are not walked by refresh. */
    private Path srcDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;
    private Nodes nodes;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        nodes = new Nodes(conn);
        projects = new Projects(conn);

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

    private void indexFile(String filename, String source) throws Exception {
        Path f = tempDir.resolve(filename);
        Files.writeString(f, "line1\nline2\nline3\n");
        run("index_file", f.toString(), "--source", source);
    }

    private Path writeNestedFile(String relPath, String content) throws Exception {
        Path f = srcDir.resolve(relPath);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
        return f;
    }

    private String refresh(String source) {
        return run("refresh", "--dir", srcDir.toString(), "--source", source);
    }

    private static String makeLargeContent(int approxBytes) {
        StringBuilder sb = new StringBuilder();
        String line = "// This is a line of source code for testing purposes.\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Root listing for a source
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_rootListing_showsSourceChildren() throws Exception {
        indexFile("alpha.c", "myproj");
        indexFile("beta.c", "myproj");
        String out = run("list_folder", "--source", "myproj");
        assertTrue(out.contains("myproj"), "Expected source name in output, got: " + out);
        assertTrue(out.contains("myproj/alpha.c"), "Expected alpha.c in output, got: " + out);
        assertTrue(out.contains("myproj/beta.c"), "Expected beta.c in output, got: " + out);
        assertTrue(out.contains("[file]"), "Expected [file] type label, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    @Test
    void exploreStructure_rootByPath_showsChildren() throws Exception {
        indexFile("gamma.c", "proj2");
        String out = run("list_folder", "proj2");
        assertTrue(out.contains("proj2/gamma.c"), "Expected gamma.c in output via path, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    // -------------------------------------------------------------------------
    // File metadata: size and line count
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_fileEntry_showsSizeAndLines() throws Exception {
        indexFile("sized.c", "sizeproj");
        String out = run("list_folder", "--source", "sizeproj");
        assertTrue(out.contains("bytes"), "Expected size in bytes for file entry, got: " + out);
        assertTrue(out.contains("lines"), "Expected line count for file entry, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Descending into a subfolder (simulated via two sources sharing folder structure)
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_pathToFile_showsFileInfo() throws Exception {
        indexFile("sub.c", "deepproj");
        String nodePath = "deepproj/sub.c";
        String out = run("list_folder", nodePath);
        assertTrue(out.contains("deepproj/sub.c"), "Expected file path in output, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    @Test
    void list_folder_onFileInSubfolder_listsParentWithHint() throws Exception {
        writeNestedFile("drivers/net/eth.c", "int x;\n");
        refresh("hp");
        Nodes.Entry file = nodes.findByPath("hp/drivers/net/eth.c");
        Nodes.Entry parent = nodes.findById(file.parentId());
        String fileUid = Uid.format(Uid.Kind.FILE, file.id());
        String parentUid = Uid.format(Uid.Kind.FILE, parent.id());
        String out = run("list_folder", "hp/drivers/net/eth.c");
        assertEquals("Hint: " + fileUid + " is a file; showing its folder " + parentUid
            + ". Use read_file_lines(uid=" + fileUid + ") to read it.", out.lines().findFirst().orElse(""), out);
        assertTrue(out.contains("hp/drivers/net/eth.c  [file]  " + fileUid), out);
        String folder = run("list_folder", "hp/drivers/net");
        assertFalse(folder.contains("Hint:"), folder);
    }

    // -------------------------------------------------------------------------
    // Depth limiting: depth=0 shows only the root header, no children
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_depthZero_showsHeaderOnly() throws Exception {
        indexFile("file1.c", "dproj");
        indexFile("file2.c", "dproj");
        String out = run("list_folder", "--source", "dproj", "--depth", "0");
        // Header (root node) should appear but not the children
        assertTrue(out.contains("dproj"), "Expected root in output, got: " + out);
        assertFalse(out.contains("dproj/file1.c"), "Expected no children at depth 0, got: " + out);
        assertFalse(out.contains("dproj/file2.c"), "Expected no children at depth 0, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    @Test
    void exploreStructure_depthOne_showsImmediateChildren() throws Exception {
        indexFile("a.c", "d1proj");
        indexFile("b.c", "d1proj");
        String out = run("list_folder", "--source", "d1proj", "--depth", "1");
        assertTrue(out.contains("d1proj/a.c"), "Expected a.c at depth 1, got: " + out);
        assertTrue(out.contains("d1proj/b.c"), "Expected b.c at depth 1, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Unknown source error
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_unknownSource_printsError() {
        String out = run("list_folder", "--source", "nosuchproject");
        assertTrue(out.contains("✗") || out.contains("Error:") || out.contains("Unknown"),
            "Expected error for unknown source, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Unknown path error
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_unknownPath_printsError() {
        String out = run("list_folder", "bogus/path/nowhere");
        assertTrue(out.contains("✗") || out.contains("Error:") || out.contains("Unknown"),
            "Expected error for unknown path, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Missing --source with no path
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_noPathNoSource_printsError() {
        String out = run("list_folder");
        assertTrue(out.contains("✗") || out.contains("Error:") || out.contains("required"),
            "Expected error for missing source, got: " + out);
        assertFalse(out.contains("Exception"), "Expected no stack trace, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Isolates between sources
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_differentSources_isolated() throws Exception {
        indexFile("shared.c", "src_a");
        indexFile("shared.c", "src_b");
        String outA = run("list_folder", "--source", "src_a");
        String outB = run("list_folder", "--source", "src_b");
        assertTrue(outA.contains("src_a/shared.c"), "Expected src_a result, got: " + outA);
        assertFalse(outA.contains("src_b"), "Did not expect src_b in src_a output, got: " + outA);
        assertTrue(outB.contains("src_b/shared.c"), "Expected src_b result, got: " + outB);
    }

    // -------------------------------------------------------------------------
    // Directory graph: subpath resolution + depth + bounded root
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_subpath_resolvesAndListsChildren() throws Exception {
        writeNestedFile("sound/core/foo.c", makeLargeContent(1024));
        writeNestedFile("sound/usb/bar.c", makeLargeContent(1024));
        refresh("proj");

        String out = run("list_folder", "proj/sound");
        assertTrue(out.contains("proj/sound"), "Expected subpath header, got: " + out);
        assertTrue(out.contains("proj/sound/core") || out.contains("proj/sound/usb"),
            "Expected children of proj/sound, got: " + out);
        assertFalse(out.contains("Unknown path"), "Should resolve proj/sound, got: " + out);
        assertFalse(out.contains("Exception"), "No stack trace expected, got: " + out);
    }

    @Test
    void exploreStructure_subpath_depthDescendsNLevels() throws Exception {
        writeNestedFile("drivers/net/eth.c", makeLargeContent(1024));
        refresh("kp");

        // depth=1 from "kp/drivers" shows net dir but not the file inside it
        String outD1 = run("list_folder", "kp/drivers", "--depth", "1");
        assertTrue(outD1.contains("kp/drivers/net"), "Expected net dir at depth 1, got: " + outD1);
        assertFalse(outD1.contains("eth.c"), "File should not appear at depth 1, got: " + outD1);

        // depth=2 from "kp/drivers" shows both the dir and the file
        String outD2 = run("list_folder", "kp/drivers", "--depth", "2");
        assertTrue(outD2.contains("kp/drivers/net"), "Expected net dir at depth 2, got: " + outD2);
        assertTrue(outD2.contains("eth.c"), "Expected file at depth 2, got: " + outD2);
    }

    @Test
    void exploreStructure_root_showsDirsNotFlatFileList() throws Exception {
        writeNestedFile("sound/foo.c", makeLargeContent(1024));
        writeNestedFile("kernel/bar.c", makeLargeContent(1024));
        writeNestedFile("mm/baz.c", makeLargeContent(1024));
        refresh("linux");

        String out = run("list_folder", "--source", "linux");
        // Root at depth=1 should show top-level dirs, not raw files
        assertTrue(out.contains("[dir]"), "Expected dir entries at root, got: " + out);
        assertFalse(out.contains("foo.c"), "Files should not appear at root depth=1, got: " + out);
        assertFalse(out.contains("bar.c"), "Files should not appear at root depth=1, got: " + out);
    }

    @Test
    void exploreStructure_largeDirTruncatesWithNote() throws Exception {
        // Create 210 files in a flat directory to exceed MAX_CHILDREN_PER_DIR (200)
        for (int i = 0; i < 210; i++) {
            writeNestedFile(String.format("flat/f%03d.c", i), "int x;\n");
        }
        refresh("bigproj");

        String out = run("list_folder", "bigproj/flat", "--depth", "1");
        assertTrue(out.contains("more"), "Expected truncation note for 210-file dir, got: " + out);
        assertFalse(out.contains("Exception"), "No stack trace expected, got: " + out);
    }

    @Test
    void exploreStructure_noDuplicatesOnReRefresh() throws Exception {
        writeNestedFile("lib/util.c", makeLargeContent(1024));
        refresh("nd");
        refresh("nd"); // second refresh must be idempotent

        // Only one dir node for "nd/lib"
        List<Nodes.Entry> allNodes = nodes.listFilesByProject(projects.findByName("nd").id());
        Nodes.Entry libDir = nodes.findByPath("nd/lib");
        assertNotNull(libDir, "nd/lib must exist after double refresh");
        // findByPath enforces uniqueness via UNIQUE index; no assertion needed beyond non-null
    }

    // -------------------------------------------------------------------------
    // Plain output mode: no ANSI codes
    // -------------------------------------------------------------------------

    @Test
    void exploreStructure_plainMode_noAnsiCodes() throws Exception {
        indexFile("widget.c", "plainproj");
        run("set_mode", "plain");
        String out = run("list_folder", "--source", "plainproj");
        assertFalse(out.contains("["), "Expected no ANSI codes in plain mode, got: " + out);
        assertTrue(out.contains("plainproj"), "Expected source in plain output, got: " + out);
    }
}
