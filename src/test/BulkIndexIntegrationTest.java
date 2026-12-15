// @file_purpose End-to-end integration test: bulk ingest (refresh with filter) → reindex → eval, gated on Meili.
// @keywords bulk index refresh reindex filter binary vcs_dirs large max_file_kb
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Verifies the bulk-index pipeline: a fixture tree with text, binary, large, and VCS files is
 * refreshed → reindexed → eval'd. Gated on a live Meilisearch at localhost:7700; skips cleanly
 * offline.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class BulkIndexIntegrationTest {

    // Unique source name per run so parallel test runs don't collide.
    private static final String SOURCE = "bulk_integ_" + System.currentTimeMillis();

    @TempDir
    Path tempDir;

    /** Root of the synthetic fixture tree. */
    private Path fixtureDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private MeiliClient meili;
    private String indexName;

    @BeforeEach
    void setUp() throws Exception {
        fixtureDir = tempDir.resolve("fixture");
        Files.createDirectory(fixtureDir);

        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);

        LynxIndexConfiguration cfg = cli.getConfig();
        indexName = cfg.meili_index_name;

        String key = null;
        String keyEnvName = cfg.meili_master_key_env_name;
        if (keyEnvName != null && !keyEnvName.isBlank() && !"None".equalsIgnoreCase(keyEnvName)) {
            key = System.getenv(keyEnvName);
        }
        meili = new MeiliClient(cfg.meili_host, key);

        TestMeili.assumeAvailable(meili.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping BulkIndexIntegrationTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping BulkIndexIntegrationTest");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        // Best-effort Meili cleanup
        if (meili != null && meili.isReachable()) {
            try {
                String filter = "source = \"" + SOURCE + "\"";
                long task = meili.deleteDocumentsByFilter(indexName, filter);
                meili.waitForTask(task, 15_000);
            } catch (Exception ignored) {}
        }
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    // -------------------------------------------------------------------------
    // Helpers: fixture builder
    // -------------------------------------------------------------------------

    private void writeText(String relPath, String content) throws Exception {
        Path p = fixtureDir.resolve(relPath);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private void writeBinary(String relPath) throws Exception {
        Path p = fixtureDir.resolve(relPath);
        Files.createDirectories(p.getParent());
        byte[] data = new byte[]{0x7f, 'E', 'L', 'F', 0x00, 0x00, 0x00, 0x00};
        Files.write(p, data);
    }

    private void writeLarge(String relPath, int sizeKb) throws Exception {
        Path p = fixtureDir.resolve(relPath);
        Files.createDirectories(p.getParent());
        byte[] data = new byte[sizeKb * 1024];
        for (int i = 0; i < data.length; i++) data[i] = 'x';
        Files.write(p, data);
    }

    // -------------------------------------------------------------------------
    // Filter behaviour during refresh
    // -------------------------------------------------------------------------

    @Test
    void refresh_skipsVcsDir() throws Exception {
        writeText("src/main.c", "#include <stdio.h>\nint main() { return 0; }\n");
        writeText(".git/config", "[core]\n\trepositoryformatversion = 0\n");

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        // The .git file should NOT be indexed
        Nodes nodes = new Nodes(Database.getConnection());
        assertNull(nodes.findByPath(SOURCE + "/.git/config"),
            "VCS file inside .git should be skipped");
        assertNotNull(nodes.findByPath(SOURCE + "/src/main.c"),
            "Text source file should be indexed");
        assertTrue(out.contains("vcs_dirs=1"), "Summary should report 1 VCS dir skipped. Got: " + out);
    }

    @Test
    void refresh_skipsBinaryFile() throws Exception {
        writeText("kernel.c", "void init() {}\n");
        writeBinary("vmlinux.o");

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        Nodes nodes = new Nodes(Database.getConnection());
        assertEquals(Nodes.STATE_SKIPPED, nodes.findByPath(SOURCE + "/vmlinux.o").stateId(),
            "Binary file should be skipped (name-only node, ticket 2720)");
        assertTrue(new Chunks(Database.getConnection()).listByPath(SOURCE + "/vmlinux.o").isEmpty());
        assertNotNull(nodes.findByPath(SOURCE + "/kernel.c"),
            "Text file should be indexed");
        assertTrue(out.contains("binary=1"), "Summary should report binary=1. Got: " + out);
    }

    @Test
    void refresh_skipsOversizedFile() throws Exception {
        writeText("small.c", "int x = 0;\n");
        writeLarge("huge.c", 600); // 600 KB > default 512 KB ceiling

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);

        Nodes nodes = new Nodes(Database.getConnection());
        assertEquals(Nodes.STATE_SKIPPED, nodes.findByPath(SOURCE + "/huge.c").stateId(),
            "Oversized file should be skipped (name-only node, ticket 2720)");
        assertTrue(new Chunks(Database.getConnection()).listByPath(SOURCE + "/huge.c").isEmpty());
        assertNotNull(nodes.findByPath(SOURCE + "/small.c"),
            "Small file should be indexed");
        assertTrue(out.contains("large=1"), "Summary should report large=1. Got: " + out);
    }

    @Test
    void refresh_maxFilekbZero_indexesLargeFile() throws Exception {
        writeLarge("large.c", 600);

        String out = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE, "--max_file_kb", "0");

        Nodes nodes = new Nodes(Database.getConnection());
        assertNotNull(nodes.findByPath(SOURCE + "/large.c"),
            "Large file should be indexed when --max_file_kb=0");
    }

    // -------------------------------------------------------------------------
    // End-to-end: refresh → reindex → search
    // -------------------------------------------------------------------------

    @Test
    void e2e_refreshReindexSearch() throws Exception {
        // Write a fixture file with distinctive content
        writeText("mm/slab.c",
            "// kmalloc: allocate kernel memory from slab allocator\n" +
            "void *kmalloc(size_t size, gfp_t flags) {\n" +
            "    return __kmalloc(size, flags);\n}\n");
        writeBinary("mm/vmlinux.o"); // should be skipped

        // Step 1: refresh
        String refreshOut = run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        assertTrue(refreshOut.contains("added=1"), "Expected added=1. Got: " + refreshOut);
        assertTrue(refreshOut.contains("binary=1"), "Expected binary=1 skipped. Got: " + refreshOut);

        // Step 2: reindex
        String reindexOut = run("reindex", "--source", SOURCE);
        assertTrue(reindexOut.contains("Pushed") || reindexOut.contains("Reindexed"),
            "Expected reindex to push docs. Got: " + reindexOut);

        // Step 3: search for indexed content
        TestWait.waitUntil("Meilisearch lists the indexed chunks of " + SOURCE, () -> {
            try { return meili.countDocumentsForSource(indexName, SOURCE) > 0; }
            catch (Exception e) { return false; }
        });
        String searchOut = run("search", "kmalloc slab allocator", "--source", SOURCE, "--limit", "5");
        assertTrue(searchOut.contains("mm/slab.c"),
            "Expected mm/slab.c in search results. Got: " + searchOut);
    }

    // -------------------------------------------------------------------------
    // Idempotency: re-running refresh does not create duplicate chunks
    // -------------------------------------------------------------------------

    @Test
    void refresh_idempotent_noChunkDuplication() throws Exception {
        writeText("lib/util.c", "int add(int a, int b) { return a + b; }\n");

        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        Chunks chunks = new Chunks(Database.getConnection());
        List<Chunks.Entry> firstRun = chunks.listByPath(SOURCE + "/lib/util.c");
        assertFalse(firstRun.isEmpty(), "Expected chunks after first refresh");

        // Second run with same mtime should not change anything
        run("refresh", "--dir", fixtureDir.toString(), "--source", SOURCE);
        List<Chunks.Entry> secondRun = chunks.listByPath(SOURCE + "/lib/util.c");

        assertEquals(firstRun.size(), secondRun.size(), "Chunk count must be stable on re-run");
        for (int i = 0; i < firstRun.size(); i++) {
            assertEquals(firstRun.get(i).id(), secondRun.get(i).id(),
                "Chunk IDs must be unchanged on idempotent re-run");
        }
    }
}
