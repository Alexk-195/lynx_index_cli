// @file_purpose Tests that index_file stores node paths relative to the source root and validates its inputs
// @keywords index_file path-resolution relative source-root basename collision input-validation
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The whole index relies on one invariant: a node path is
 * {@code source + "/" + <file path relative to projects.path>}. Every read path
 * (read_file_lines, grep, reindex) resolves a node back to disk as
 * {@code project.path + relative}, so a node path built from the bare filename points at the
 * wrong file — and silently returns a different file's content when a same-named file happens
 * to sit at the source root. These tests pin that invariant for index_file.
 */
@org.junit.jupiter.api.Tag("slow")
public class IndexFilePathResolutionTest {

    @TempDir
    Path tempDir;

    private Path repo;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Nodes nodes;

    @BeforeEach
    void setUp() throws Exception {
        repo = tempDir.resolve("repo");
        Files.createDirectories(repo.resolve("src/deep"));
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        nodes = new Nodes(Database.getConnection());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(ps, false));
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

    private static String body(String marker) {
        StringBuilder sb = new StringBuilder("int " + marker + "() { return 0; }\n");
        while (sb.length() < 2048) sb.append("// filler line for chunking\n");
        return sb.toString();
    }

    /** Creates the source by indexing the repo, so a source root exists to be relative to. */
    private void createSource() {
        run("refresh", "--dir", repo.toString(), "--source", "demo");
    }

    // -------------------------------------------------------------------------
    // Path is stored relative to the source root
    // -------------------------------------------------------------------------

    @Test
    void fileInSubdirectory_storedRelativeToSourceRoot() throws Exception {
        Files.writeString(repo.resolve("src/deep/only.c"), body("ONLY"));
        createSource();

        run("index_file", repo.resolve("src/deep/only.c").toString(),
            "--source", "demo", "--push", "false");

        assertNotNull(nodes.findByPath("demo/src/deep/only.c"),
            "Node path must keep the directory structure relative to the source root");
        assertNull(nodes.findByPath("demo/only.c"),
            "Node path must NOT be the bare filename");
    }

    /**
     * The corruption case: two files sharing a basename in different directories previously
     * collapsed onto one node path, so the deeper file's chunks overwrote the shallower
     * file's entry and reads silently returned the wrong file's content.
     */
    @Test
    void sameBasenameInDifferentDirs_doNotCollide() throws Exception {
        Path shallow = repo.resolve("foo.c");
        Path deep = repo.resolve("src/deep/foo.c");
        Files.writeString(shallow, body("SHALLOW"));
        Files.writeString(deep, body("DEEP") + "// extra so sizes differ\n");
        createSource();

        run("index_file", deep.toString(), "--source", "demo", "--push", "false");

        Nodes.Entry shallowNode = nodes.findByPath("demo/foo.c");
        Nodes.Entry deepNode = nodes.findByPath("demo/src/deep/foo.c");
        assertNotNull(shallowNode, "Shallow file's node must survive");
        assertNotNull(deepNode, "Deep file must get its own node");

        // Each node's recorded size must match the file its path actually resolves to.
        assertEquals(Files.size(shallow), shallowNode.sizeBytes(),
            "demo/foo.c metadata must describe the shallow file");
        assertEquals(Files.size(deep), deepNode.sizeBytes(),
            "demo/src/deep/foo.c metadata must describe the deep file");
    }

    @Test
    void intermediateDirectoryNodesAreCreated() throws Exception {
        Files.writeString(repo.resolve("src/deep/nested.c"), body("NESTED"));
        createSource();

        run("index_file", repo.resolve("src/deep/nested.c").toString(),
            "--source", "demo", "--push", "false");

        Nodes.Entry dir = nodes.findByPath("demo/src/deep");
        assertNotNull(dir, "Intermediate dir nodes must exist so list_folder can reach the file");
        Nodes.Entry file = nodes.findByPath("demo/src/deep/nested.c");
        assertEquals(dir.id(), file.parentId(), "File must hang off its containing directory node");
    }

    // -------------------------------------------------------------------------
    // Input validation
    // -------------------------------------------------------------------------

    @Test
    void missingFile_isRejectedBeforeAnyDatabaseWrite() throws Exception {
        createSource();
        long before = new Chunks(Database.getConnection()).count();

        String out = run("index_file", repo.resolve("does_not_exist.c").toString(),
            "--source", "demo", "--push", "false");

        assertTrue(out.contains("File not found on disk"), "Must report the missing file. Got: " + out);
        assertEquals(before, new Chunks(Database.getConnection()).count(),
            "A missing file must not cause any chunk writes");
    }

    @Test
    void directoryInsteadOfFile_isRejected() throws Exception {
        createSource();
        String out = run("index_file", repo.resolve("src").toString(),
            "--source", "demo", "--push", "false");
        assertTrue(out.contains("Not a regular file"), "Must reject a directory. Got: " + out);
    }

    /**
     * index_file remains able to bootstrap a brand-new source (its established use across the
     * suite). The new source's root becomes the file's own directory, so the relative path is
     * just the filename and the invariant still holds.
     */
    @Test
    void newSource_isBootstrappedWithFileDirectoryAsRoot() throws Exception {
        Files.writeString(repo.resolve("src/deep/fresh.c"), body("FRESH"));

        run("index_file", repo.resolve("src/deep/fresh.c").toString(),
            "--source", "brandnew", "--push", "false");

        Projects.Entry created = new Projects(Database.getConnection()).findByName("brandnew");
        assertNotNull(created, "A new source must be created");
        assertEquals(repo.resolve("src/deep").toString(), created.path(),
            "New source root is the file's own directory");
        assertNotNull(nodes.findByPath("brandnew/fresh.c"),
            "Relative path against that root is just the filename");
    }

    @Test
    void fileOutsideSourceRoot_isRejected() throws Exception {
        createSource();
        Path outside = tempDir.resolve("outside.c");
        Files.writeString(outside, body("OUTSIDE"));

        String out = run("index_file", outside.toString(), "--source", "demo", "--push", "false");

        assertTrue(out.contains("outside source root"),
            "A file outside the source root must be rejected. Got: " + out);
        assertNull(nodes.findByPath("demo/outside.c"), "No node may be created for it");
    }

    /** A file directly at the source root still works — relative path is just the filename. */
    @Test
    void fileAtSourceRoot_stillWorks() throws Exception {
        Files.writeString(repo.resolve("top.c"), body("TOP"));
        createSource();

        run("index_file", repo.resolve("top.c").toString(), "--source", "demo", "--push", "false");

        assertNotNull(nodes.findByPath("demo/top.c"), "Root-level file keeps its simple path");
    }
}
