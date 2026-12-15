// @file_purpose Tests for node index-state lifecycle: INDEXED after chunking, ERROR on I/O failure, state preserved on metadata-only
// @keywords NODE-state STATE_INDEXED STATE_ERROR STATE_PENDING mtime metadata-only hash CRC index_file refresh
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class NodeIndexStateTest {

    @TempDir
    Path tempDir;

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

    private Path writeFile(String relPath, String content) throws Exception {
        Path f = srcDir.resolve(relPath);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
        return f;
    }

    private static String bigContent(int approxBytes) {
        StringBuilder sb = new StringBuilder();
        String line = "// This is a line of source code for testing purposes.\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // index_file: successful indexing → STATE_INDEXED
    // -------------------------------------------------------------------------

    @Test
    void indexFile_success_fileNodeIsIndexed() throws Exception {
        Path f = srcDir.resolve("hello.c");
        Files.writeString(f, bigContent(2048));
        run("index_file", f.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/hello.c");
        assertNotNull(node, "Node must exist after index_file");
        assertEquals(Nodes.STATE_INDEXED, node.stateId(),
            "File node must be STATE_INDEXED after successful indexing");
    }

    @Test
    void indexFile_success_rootDirNodeIsIndexed() throws Exception {
        Path f = srcDir.resolve("hello.c");
        Files.writeString(f, bigContent(2048));
        run("index_file", f.toString(), "--source", "proj");

        Projects.Entry proj = projects.findByName("proj");
        assertNotNull(proj);
        Nodes.Entry rootNode = nodes.findById(proj.rootNodeId());
        assertNotNull(rootNode, "Root dir node must exist");
        assertEquals(Nodes.STATE_INDEXED, rootNode.stateId(),
            "Root dir node must be STATE_INDEXED");
    }

    @Test
    void indexFile_reIndex_staysIndexed() throws Exception {
        Path f = srcDir.resolve("stable.c");
        Files.writeString(f, bigContent(2048));
        run("index_file", f.toString(), "--source", "proj");
        run("index_file", f.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/stable.c");
        assertEquals(Nodes.STATE_INDEXED, node.stateId(),
            "Re-indexed node must stay STATE_INDEXED");
    }

    // -------------------------------------------------------------------------
    // index_file: I/O failure → STATE_ERROR
    // -------------------------------------------------------------------------

    @Test
    void indexFile_readFailure_nodeIsError() throws Exception {
        Path f = srcDir.resolve("secret.c");
        Files.writeString(f, bigContent(2048));
        boolean permChanged = f.toFile().setReadable(false);
        assumePermissionsWork(permChanged, f);

        try {
            run("index_file", f.toString(), "--source", "proj");

            Nodes.Entry node = nodes.findByPath("proj/secret.c");
            assertNotNull(node, "Node must be created even on read failure");
            assertEquals(Nodes.STATE_ERROR, node.stateId(),
                "Node must be STATE_ERROR when file cannot be read");
        } finally {
            f.toFile().setReadable(true);
        }
    }

    // -------------------------------------------------------------------------
    // refresh: successful indexing → STATE_INDEXED
    // -------------------------------------------------------------------------

    @Test
    void refresh_newFile_isIndexed() throws Exception {
        writeFile("a.c", bigContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/a.c");
        assertNotNull(node, "Node must exist after refresh");
        assertEquals(Nodes.STATE_INDEXED, node.stateId(),
            "File node must be STATE_INDEXED after refresh");
    }

    @Test
    void refresh_dirNodes_areIndexed() throws Exception {
        writeFile("sub/dir/file.c", bigContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Nodes.Entry dirSub = nodes.findByPath("proj/sub");
        Nodes.Entry dirSubDir = nodes.findByPath("proj/sub/dir");
        assertNotNull(dirSub, "Dir node proj/sub must exist");
        assertNotNull(dirSubDir, "Dir node proj/sub/dir must exist");
        assertEquals(Nodes.STATE_INDEXED, dirSub.stateId(),
            "Intermediate dir node must be STATE_INDEXED");
        assertEquals(Nodes.STATE_INDEXED, dirSubDir.stateId(),
            "Intermediate dir node must be STATE_INDEXED");
    }

    @Test
    void refresh_rootDirNode_isIndexed() throws Exception {
        writeFile("file.c", bigContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Projects.Entry proj = projects.findByName("proj");
        assertNotNull(proj);
        Nodes.Entry rootNode = nodes.findById(proj.rootNodeId());
        assertEquals(Nodes.STATE_INDEXED, rootNode.stateId(),
            "Root dir node must be STATE_INDEXED after refresh");
    }

    @Test
    void refresh_contentChanged_reIndexedStaysIndexed() throws Exception {
        Path f = writeFile("mod.c", bigContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Files.writeString(f, bigContent(2048) + "\n// changed");
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/mod.c");
        assertEquals(Nodes.STATE_INDEXED, node.stateId(),
            "Re-indexed file must remain STATE_INDEXED");
    }

    @Test
    void refresh_unchanged_preservesIndexedState() throws Exception {
        Path f = writeFile("stable.c", bigContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        // Second refresh — mtime pre-filter fires, state must be preserved
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/stable.c");
        assertEquals(Nodes.STATE_INDEXED, node.stateId(),
            "Unchanged file must stay STATE_INDEXED on re-refresh");
    }

    @Test
    void refresh_metadataOnly_preservesIndexedState() throws Exception {
        Path f = writeFile("touched.c", bigContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        // Touch: bump mtime, content unchanged → metadata-only path
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("meta_only=1"), "Expected meta_only path. Got: " + out);
        Nodes.Entry node = nodes.findByPath("proj/touched.c");
        assertEquals(Nodes.STATE_INDEXED, node.stateId(),
            "Metadata-only update must preserve STATE_INDEXED");
    }

    // -------------------------------------------------------------------------
    // refresh: I/O failure → STATE_ERROR
    // -------------------------------------------------------------------------

    @Test
    void refresh_readFailure_nodeIsError() throws Exception {
        Path f = writeFile("restricted.c", bigContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        // First index it successfully
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        assertEquals(Nodes.STATE_INDEXED, nodes.findByPath("proj/restricted.c").stateId());

        // Bump mtime first (requires write access), then revoke read permission
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        boolean permChanged = f.toFile().setReadable(false);
        assumePermissionsWork(permChanged, f);

        try {
            run("refresh", "--dir", srcDir.toString(), "--source", "proj");

            Nodes.Entry node = nodes.findByPath("proj/restricted.c");
            assertNotNull(node, "Node must still exist after read failure");
            assertEquals(Nodes.STATE_ERROR, node.stateId(),
                "Node must be STATE_ERROR when file becomes unreadable");
        } finally {
            f.toFile().setReadable(true);
        }
    }

    // -------------------------------------------------------------------------
    // status --details state counts reflect reality
    // -------------------------------------------------------------------------

    @Test
    void statusDetails_afterIndex_showsIndexedNotPending() throws Exception {
        writeFile("a.c", bigContent(2048));
        writeFile("sub/b.c", bigContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        baos.reset();
        cli.initializeArgs(new String[]{"status", "--details", "true"});
        cli.runNonInteractive();
        String out = baos.toString();

        // There should be no pending nodes (all either indexed or dir-indexed)
        // The output line looks like "  - pending: N nodes"
        assertFalse(out.matches("(?s).*pending: [1-9]\\d* nodes.*"),
            "After indexing, status --details must not show pending nodes. Got:\n" + out);
        assertTrue(out.matches("(?s).*indexed: [1-9]\\d* nodes.*"),
            "After indexing, status --details must show indexed nodes. Got:\n" + out);
    }

    // -------------------------------------------------------------------------
    // Helper
    // -------------------------------------------------------------------------

    private static void assumePermissionsWork(boolean permChanged, Path f) {
        // Skip this test if we can't restrict read permissions (e.g. running as root)
        org.junit.jupiter.api.Assumptions.assumeTrue(permChanged && !f.toFile().canRead(),
            "Skipping: cannot restrict file read permissions (may be running as root)");
    }
}
