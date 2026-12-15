// @file_purpose Tests for the duplicates command: groups within/across sources, NULL hashes, empty files, limit, unknown source, json.
// @keywords duplicates CRC32 hash size wasted bytes NULL hash empty files limit source json
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.*;

public class DuplicatesCommandTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;
    private Nodes nodes;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        nodes = new Nodes(conn);
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private void addFile(String project, String relPath, Long size, Long hash) throws Exception {
        Projects projects = new Projects(conn);
        Projects.Entry p = projects.findByName(project);
        if (p == null) { projects.ensureProject(project, tempDir.toString()); p = projects.findByName(project); }
        Nodes.UpsertResult r = nodes.addOrUpdate(p.id(), null, Nodes.TYPE_FILE, project + "/" + relPath, size, 1L);
        if (hash != null) nodes.setHash(r.entry().id(), hash);
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private void fixture() throws Exception {
        addFile("a", "x1.txt", 100L, 0xABCDL);
        addFile("a", "x2.txt", 100L, 0xABCDL);
        addFile("a", "x3.txt", 100L, 0xABCDL);     // group 1: 3 copies in a, wasted 200
        addFile("a", "y1.txt", 50L, 0x1111L);
        addFile("b", "y2.txt", 50L, 0x1111L);      // group 2 across a/b, wasted 50
        addFile("a", "e1.txt", 0L, 0x0L);
        addFile("a", "e2.txt", 0L, 0x0L);          // empty files, skipped
        addFile("a", "same_hash_other_size.txt", 77L, 0xABCDL); // same hash, different size
        addFile("b", "n1.txt", 10L, null);
        addFile("b", "n2.txt", 10L, null);         // NULL hashes
    }

    @Test
    void allSources_findsWithinAndAcrossGroups_orderedByWaste() throws Exception {
        fixture();
        String out = run("duplicates");
        assertTrue(out.contains("copies 3  wasted 200 B"), out);
        assertTrue(out.contains("copies 2  wasted 50 B"), out);
        assertTrue(out.indexOf("wasted 200") < out.indexOf("wasted 50"), out);
        assertTrue(out.contains("a/y1.txt") && out.contains("b/y2.txt"), out);
        assertFalse(out.contains("e1.txt"), "empty files skipped: " + out);
        assertFalse(out.contains("same_hash_other_size"), out);
        assertTrue(out.contains("2 group(s), 5 file(s), 250 byte(s) wasted"), out);
    }

    @Test
    void sourceFilter_limitsToOneSource_andReportsNullHashes() throws Exception {
        fixture();
        String out = run("duplicates", "--source", "a");
        assertTrue(out.contains("1 group(s), 3 file(s), 200 byte(s) wasted"), out);
        assertFalse(out.contains("b/y2.txt"), out);
        String outB = run("duplicates", "--source", "b");
        assertTrue(outB.contains("0 group(s)"), outB);
        assertTrue(outB.contains("2 file(s) have no hash") && outB.contains("refresh"), outB);
    }

    @Test
    void limit_capsGroups_summaryStillCountsAll() throws Exception {
        fixture();
        String out = run("duplicates", "--limit", "1");
        assertTrue(out.contains("wasted 200 B"), out);
        assertFalse(out.contains("wasted 50 B"), out);
        assertTrue(out.contains("2 group(s)") && out.contains("showing 1 groups"), out);
    }

    @Test
    void minSize_skipsSmallFiles() throws Exception {
        fixture();
        String out = run("duplicates", "--min_size", "60");
        assertTrue(out.contains("1 group(s)"), out);
        assertFalse(out.contains("y1.txt"), out);
    }

    @Test
    void unknownSource_failsAndListsValidSources() throws Exception {
        fixture();
        String out = run("duplicates", "--source", "nope");
        assertTrue(out.contains("Unknown source: nope") && out.contains("Available: a, b"), out);
    }

    @Test
    void manyCopies_capsFilesPerGroup() throws Exception {
        for (int i = 0; i < 25; i++) addFile("a", String.format("f%02d.txt", i), 5L, 0x77L);
        String out = run("duplicates");
        assertTrue(out.contains("copies 25"), out);
        assertTrue(out.contains("... 5 more"), out);
    }

    @Test
    void json_emitsGroupsAndTotals() throws Exception {
        fixture();
        String out = run("duplicates", "--json");
        assertTrue(out.contains("\"hash\":\"0000abcd\"") && out.contains("\"copies\":3"), out);
        assertTrue(out.contains("\"total_wasted_bytes\":250") && out.contains("\"null_hash_files\":2"), out);
    }
}
