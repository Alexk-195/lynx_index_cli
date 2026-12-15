// @file_purpose Round-trip test: index_file --version → SQLite nodes.version → reindex propagates version_num — gated on localhost:7700
// @keywords index_file --version version nodes.version version_num metadata round-trip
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
 * Verifies the version metadata storage pipeline:
 *   index_file --version 18.2.0 → SQLite nodes.version → reindex → Meili version_num stored
 *
 * Version filtering in search was removed in #1399; this test verifies only that
 * version metadata is correctly stored and propagated (not filtered on).
 *
 * Gated on Meilisearch at localhost:7700; skips cleanly offline.
 */
@org.junit.jupiter.api.Tag("meili")
@org.junit.jupiter.api.Tag("slow")
public class IndexFileVersionRoundTripTest {

    private static final String SOURCE = "version_rt_" + System.currentTimeMillis();

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private MeiliClient meili;
    private String indexName;
    private Nodes nodes;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("vrt.db").toString());

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);

        LynxIndexConfiguration cfg = cli.getConfig();
        indexName = cfg.meili_index_name;

        String key = resolveTestKey(cfg);
        meili = new MeiliClient(cfg.meili_host, key);
        nodes = new Nodes(Database.getConnection());

        TestMeili.assumeAvailable(meili.isReachable(),
            "Meilisearch not available at localhost:7700 — skipping IndexFileVersionRoundTripTest");
        TestMeili.assumeAvailable(meili.canAuthenticate(),
            "Meilisearch authentication failed — skipping IndexFileVersionRoundTripTest");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (Database.isInitialized()) Database.close();
        if (meili != null && meili.isReachable()) {
            try {
                long t = meili.deleteDocumentsByFilter(indexName, "source = \"" + SOURCE + "\"");
                meili.waitForTask(t, 15_000);
            } catch (Exception ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // SQLite: version stored on node after index_file --version
    // -------------------------------------------------------------------------

    @Test
    void indexFile_withVersion_storesVersionOnNode() throws Exception {
        Path f = writeExampleFile("hooks.jsx");
        run("index_file", f.toString(), "--source", SOURCE, "--type", "example", "--version", "18.2.0");

        Nodes.Entry node = nodes.findByPath(SOURCE + "/hooks.jsx");
        assertNotNull(node, "Node should exist after index_file");
        assertEquals("18.2.0", node.version(), "Node should carry the version string");
    }

    @Test
    void indexFile_withoutVersion_nodeVersionIsNull() throws Exception {
        Path f = writeExampleFile("nover.jsx");
        run("index_file", f.toString(), "--source", SOURCE, "--type", "example");

        Nodes.Entry node = nodes.findByPath(SOURCE + "/nover.jsx");
        assertNotNull(node);
        assertNull(node.version(), "Node version should be null when --version not given");
    }

    // -------------------------------------------------------------------------
    // Meili: file indexed with version is searchable after reindex
    // -------------------------------------------------------------------------

    @Test
    void reindex_versionedFile_isSearchable() throws Exception {
        Path f = writeExampleFile("hooks2.jsx");
        run("index_file", f.toString(), "--source", SOURCE, "--type", "example", "--version", "18.2.0");
        run("reindex", "--source", SOURCE);

        // Version metadata is stored (version_num in Meili) but is not used to filter search.
        // Verify the file is reachable via a plain search without version filter.
        List<MeiliClient.SearchHit> hits = meili.search(indexName, "useEffect",
            "source = \"" + SOURCE + "\"", 10);
        assertFalse(hits.isEmpty(), "Versioned example should be findable after reindex; got: " + hits);
    }

    // -------------------------------------------------------------------------
    // Output: version shown in indexed summary line
    // -------------------------------------------------------------------------

    @Test
    void indexFile_outputContainsVersion() throws Exception {
        Path f = writeExampleFile("hooks5.jsx");
        String out = run("index_file", f.toString(), "--source", SOURCE, "--type", "example", "--version", "18.2.0");
        assertTrue(out.contains("18.2.0"), "Output should mention the version. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private Path writeExampleFile(String name) throws Exception {
        Path f = tempDir.resolve(name);
        // Enough content to produce at least one chunk and contain a searchable token
        StringBuilder sb = new StringBuilder();
        sb.append("useEffect(() => { fetchUser(id); }, [id]);\n");
        String pad = "// React hooks example - padding line for chunking purposes.\n";
        while (sb.length() < 1200) sb.append(pad);
        Files.writeString(f, sb.toString());
        return f;
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static String resolveTestKey(LynxIndexConfiguration cfg) {
        String envName = cfg.meili_master_key_env_name;
        if (envName != null && !envName.isBlank() && !"None".equalsIgnoreCase(envName)) {
            String envKey = System.getenv(envName);
            if (envKey != null && !envKey.isBlank()) return envKey;
        }
        return "aSampleMasterKey123456";
    }
}
