// @file_purpose Integration tests for index_file command: project/root-node setup, chunking, idempotent re-index
// @keywords index_file root_node_id typeId chunking Meilisearch push --push --type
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

public class IndexFileCommandTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;
    private Chunks chunks;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        chunks = new Chunks(conn);
        projects = new Projects(conn);

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
        // index_file pushes to Meilisearch by default. These tests cover the SQLite side only,
        // so point the client at a dead port: the push is attempted, refused immediately, and
        // no real index is touched — deterministic whether or not Meili runs on this machine.
        cli.getConfig().meili_host = UNREACHABLE_MEILI;
    }

    /** Host that always refuses instantly — nothing listens on port 1. */
    private static final String UNREACHABLE_MEILI = "http://127.0.0.1:1";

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

    // Build a file with enough content to produce at least one chunk (> 1 KB)
    private Path writeFile(String name, String content) throws Exception {
        Path f = tempDir.resolve(name);
        Files.writeString(f, content);
        return f;
    }

    private static String makeLargeContent(int approxBytes) {
        StringBuilder sb = new StringBuilder();
        String line = "// This is a line of source code for testing purposes.\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Project and root node setup
    // -------------------------------------------------------------------------

    @Test
    void firstIndex_createsProjectRow() throws Exception {
        Path f = writeFile("hello.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "mylib");

        Projects.Entry proj = projects.findByName("mylib");
        assertNotNull(proj, "Expected project 'mylib' to be created");
        assertEquals("mylib", proj.name());
    }

    @Test
    void firstIndex_setsRootNodeId() throws Exception {
        Path f = writeFile("hello.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "mylib");

        Projects.Entry proj = projects.findByName("mylib");
        assertNotNull(proj.rootNodeId(), "Expected root_node_id to be set after first index");
    }

    @Test
    void firstIndex_rootNodeIsDirType() throws Exception {
        Path f = writeFile("hello.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "mylib");

        Projects.Entry proj = projects.findByName("mylib");
        Nodes nodes = new Nodes(conn);
        Nodes.Entry rootNode = nodes.findById(proj.rootNodeId());
        assertNotNull(rootNode);
        assertEquals(Nodes.TYPE_DIR, rootNode.typeId());
    }

    // -------------------------------------------------------------------------
    // Chunk creation
    // -------------------------------------------------------------------------

    @Test
    void indexFile_producesChunks() throws Exception {
        Path f = writeFile("src.c", makeLargeContent(3072));
        run("index_file", f.toString(), "--source", "testproject");

        long count = chunks.count();
        assertTrue(count >= 2, "Expected at least 2 chunks for 3 KB file, got " + count);
    }

    @Test
    void indexFile_chunkLineRangesAreValid() throws Exception {
        Path f = writeFile("src.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "proj");

        List<Chunks.Entry> list = chunks.listByPath("proj/src.c");
        assertFalse(list.isEmpty());
        for (Chunks.Entry e : list) {
            assertTrue(e.startLine() >= 1, "startLine must be >= 1");
            assertTrue(e.endLine() >= e.startLine(), "endLine must be >= startLine");
            assertTrue(e.startByte() >= 0, "startByte must be >= 0");
            assertTrue(e.endByte() > e.startByte(), "endByte must be > startByte");
        }
    }

    @Test
    void indexFile_chunksOrderedByStartByte() throws Exception {
        Path f = writeFile("sorted.c", makeLargeContent(4096));
        run("index_file", f.toString(), "--source", "proj");

        List<Chunks.Entry> list = chunks.listByPath("proj/sorted.c");
        for (int i = 1; i < list.size(); i++) {
            assertTrue(list.get(i).startByte() > list.get(i - 1).startByte(),
                "Chunks should be ordered by startByte");
        }
    }

    // -------------------------------------------------------------------------
    // Idempotent re-index
    // -------------------------------------------------------------------------

    @Test
    void reIndex_replacesChunksCleanly() throws Exception {
        Path f = writeFile("reindex.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "proj");
        long countAfterFirst = chunks.count();
        assertTrue(countAfterFirst > 0);

        // Re-index same file
        run("index_file", f.toString(), "--source", "proj");
        long countAfterSecond = chunks.count();

        // Chunk count should be stable (same file → same chunks)
        assertEquals(countAfterFirst, countAfterSecond,
            "Re-indexing same file should not add duplicate chunks");
    }

    @Test
    void reIndex_withSmallerFile_noStaleChunks() throws Exception {
        // Index a large file, then re-index a smaller version
        Path f = writeFile("shrink.c", makeLargeContent(4096));
        run("index_file", f.toString(), "--source", "proj");
        long largeCount = chunks.count();
        assertTrue(largeCount >= 3);

        // Overwrite with smaller content
        Files.writeString(f, makeLargeContent(1200));
        run("index_file", f.toString(), "--source", "proj");
        long smallCount = chunks.count();

        assertTrue(smallCount < largeCount,
            "After re-indexing smaller file, chunk count must decrease. was="
                + largeCount + " now=" + smallCount);
    }

    // -------------------------------------------------------------------------
    // Summary output
    // -------------------------------------------------------------------------

    @Test
    void indexFile_printsSummary() throws Exception {
        Path f = writeFile("hello.c", makeLargeContent(2048));
        String out = run("index_file", f.toString(), "--source", "mylib");

        assertTrue(out.contains("hello.c") || out.contains(f.toString()),
            "Output should mention the file name. Got: " + out);
        assertTrue(out.matches("(?s).*\\d+.*chunk.*") || out.matches("(?s).*chunk.*\\d+.*"),
            "Output should mention chunk count. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Type parameter
    // -------------------------------------------------------------------------

    @Test
    void indexFile_defaultTypeIsCode() throws Exception {
        Path f = writeFile("mod.c", makeLargeContent(2048));
        // No --type specified; should succeed without error
        String out = run("index_file", f.toString(), "--source", "proj");
        // Project should be created and chunks written
        assertNotNull(projects.findByName("proj"));
        assertTrue(chunks.count() > 0);
    }

    @Test
    void indexFile_explicitTypeDocs() throws Exception {
        Path f = writeFile("readme.md", makeLargeContent(2048));
        String out = run("index_file", f.toString(), "--source", "docs", "--type", "docs");
        assertNotNull(projects.findByName("docs"));
        assertTrue(chunks.count() > 0);
    }

    // -------------------------------------------------------------------------
    // Meilisearch push (--push)
    // -------------------------------------------------------------------------

    @Test
    void indexFile_byDefault_attemptsMeiliPush() throws Exception {
        Path f = writeFile("push.c", makeLargeContent(2048));
        String out = run("index_file", f.toString(), "--source", "proj");

        // Meili is unreachable in this fixture, so the attempt surfaces as a warning.
        assertTrue(out.contains("Meilisearch"),
            "Default run should try to push to Meilisearch. Got: " + out);
    }

    @Test
    void indexFile_pushFalse_skipsMeiliEntirely() throws Exception {
        Path f = writeFile("nopush.c", makeLargeContent(2048));
        String out = run("index_file", f.toString(), "--source", "proj", "--push", "false");

        assertFalse(out.contains("Meilisearch"),
            "--push false must not contact Meilisearch. Got: " + out);
    }

    @Test
    void indexFile_unreachableMeili_stillWritesChunks() throws Exception {
        Path f = writeFile("resilient.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "proj");

        assertFalse(chunks.listByPath("proj/resilient.c").isEmpty(),
            "SQLite chunks must be written even when the Meilisearch push fails");
    }

    @Test
    void indexFile_pushFalse_writesChunks() throws Exception {
        Path f = writeFile("sqliteonly.c", makeLargeContent(2048));
        run("index_file", f.toString(), "--source", "proj", "--push", "false");

        assertFalse(chunks.listByPath("proj/sqliteonly.c").isEmpty(),
            "--push false must still write the SQLite chunks");
    }
}
