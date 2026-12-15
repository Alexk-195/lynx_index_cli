// @file_purpose Tests for ticket 1910: find_files glob wildcards, LIKE escaping, FTS-driven plan, and source validation in find_files/search/count.
// @keywords find_files glob wildcard LIKE ESCAPE source validation Unknown source search count checkSources
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class FindFilesGlobTest {

    @TempDir
    Path tempDir;

    private Connection conn;
    private NodesFts fts;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private long linuxId, otherId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        fts = new NodesFts(conn);
        Projects p = new Projects(conn);
        linuxId = p.ensureProject("linux", "/tmp/linux").id();
        otherId = p.ensureProject("other", "/tmp/other").id();

        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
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

    private void addFile(long projectId, String path) throws Exception {
        String filename = path.substring(path.lastIndexOf('/') + 1);
        long id;
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO nodes(project_id, type_id, state_id, path) VALUES (?,1,1,?)",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, projectId);
            ps.setString(2, path);
            ps.executeUpdate();
            try (var rs = ps.getGeneratedKeys()) { rs.next(); id = rs.getLong(1); }
        }
        fts.upsert(id, filename, path);
    }

    private void seed() throws Exception {
        addFile(linuxId, "linux/Kconfig");
        addFile(linuxId, "linux/init/Kconfig.debug");
        addFile(linuxId, "linux/drivers/net/a.c");
        addFile(linuxId, "linux/drivers/net/b.h");
        addFile(linuxId, "linux/drivers/sun_uflash.c");
        addFile(linuxId, "linux/include/se.h");
        addFile(linuxId, "linux/include/sexy.h");
        addFile(linuxId, "linux/lib/sunXuflash.c");
        addFile(linuxId, "linux/lib/100%_done.txt");
        addFile(linuxId, "linux/lib/100xy_done.txt");
        addFile(otherId, "other/main.c");
    }

    private List<String> paths(String q, String src, int limit) throws Exception {
        List<String> r = new ArrayList<>();
        for (NodesFts.Entry e : fts.search(q, src, limit)) r.add(e.path());
        java.util.Collections.sort(r);
        return r;
    }

    @Test
    void starPrefixMatchesWholeFilename() throws Exception {
        seed();
        assertEquals(List.of("linux/Kconfig", "linux/init/Kconfig.debug"), paths("Kconfig*", null, 20));
        assertEquals(List.of("linux/Kconfig", "linux/init/Kconfig.debug"), paths("kconfig*", null, 20));
        // whole filename: "onfig*" must not match inside the name
        assertEquals(List.of(), paths("onfig*", null, 20));
    }

    @Test
    void starSuffixAndSourceFilter() throws Exception {
        seed();
        assertEquals(List.of("linux/drivers/net/a.c", "linux/drivers/sun_uflash.c", "linux/lib/sunXuflash.c"),
            paths("*.c", "linux", 20));
        assertEquals(List.of("other/main.c"), paths("*.c", "other", 20));
        assertEquals(4, paths("*.c", "linux,other", 20).size());
    }

    @Test
    void questionMarkMatchesExactlyOneChar() throws Exception {
        seed();
        assertEquals(List.of("linux/include/se.h"), paths("??.h", null, 20));
        assertEquals(List.of("linux/drivers/net/b.h", "linux/include/se.h"), paths("*?.h", null, 20).stream()
            .filter(x -> !x.endsWith("sexy.h")).toList());
        assertEquals(List.of("linux/include/sexy.h"), paths("se??.h", null, 20));
    }

    @Test
    void literalUnderscoreAndPercentAreEscaped() throws Exception {
        seed();
        assertEquals(List.of("linux/drivers/sun_uflash.c"), paths("sun_u*", null, 20));
        assertEquals(List.of("linux/lib/100%_done.txt"), paths("100%_*", null, 20));
        assertEquals(List.of("linux/lib/100%_done.txt"), paths("100%*", null, 20));
        assertEquals(List.of("linux/lib/100%_done.txt"), paths("*0%_done.t?t", "linux", 20));
    }

    @Test
    void patternWithSlashMatchesWholePath() throws Exception {
        seed();
        assertEquals(List.of("linux/drivers/net/a.c"), paths("drivers/net/*.c", null, 20));
        assertEquals(List.of("linux/drivers/net/a.c"), paths("linux/drivers/net/*.c", "linux", 20));
        assertEquals(List.of(), paths("et/*.c", null, 20));
        assertEquals(List.of("linux/drivers/net/a.c", "linux/drivers/net/b.h"), paths("linux/drivers/net/?.*", null, 20));
    }

    @Test
    void noWildcardStillSubstring() throws Exception {
        seed();
        assertEquals(List.of("linux/drivers/sun_uflash.c"), paths("uflash", "linux", 20).stream()
            .filter(x -> x.contains("sun_")).toList());
        assertEquals(2, paths("uflash", null, 20).size());
        assertEquals(List.of("linux/Kconfig", "linux/init/Kconfig.debug"), paths("KCONFIG", null, 20));
    }

    @Test
    void limitIsApplied() throws Exception {
        seed();
        assertEquals(2, fts.search("*.c", null, 2).size());
        assertEquals(1, fts.search("*.c", "linux", 1).size());
    }

    @Test
    void globWithSourceFilterStaysFtsDriven() throws Exception {
        seed();
        String sql = "SELECT f.rowid, f.filename, f.path FROM nodes_fts f"
            + " CROSS JOIN nodes n ON n.id = f.rowid CROSS JOIN projects p ON p.id = n.project_id"
            + " WHERE f.filename LIKE 'Kconfig%' AND p.name = 'linux' LIMIT 5";
        StringBuilder plan = new StringBuilder();
        try (PreparedStatement ps = conn.prepareStatement("EXPLAIN QUERY PLAN " + sql);
             var rs = ps.executeQuery()) {
            while (rs.next()) plan.append(rs.getString("detail")).append('\n');
        }
        String text = plan.toString();
        assertTrue(text.contains("SCAN f VIRTUAL TABLE"), "FTS table must drive: " + text);
        assertFalse(text.contains("SCAN n") || text.contains("SCAN p"), "No scan of nodes/projects: " + text);
    }

    // ---- source validation ----

    @Test
    void checkSourcesHelper() throws Exception {
        assertNull(Projects.checkSources(null));
        assertNull(Projects.checkSources(""));
        assertNull(Projects.checkSources("linux"));
        assertNull(Projects.checkSources("linux, other"));
        assertNull(Projects.checkSources("[\"linux\",\"other\"]"));
        assertEquals("Unknown source: nosuch. Available: linux, other", Projects.checkSources("nosuch"));
        assertEquals("Unknown source: nosuch. Available: linux, other", Projects.checkSources("linux,nosuch"));
        assertEquals("Unknown source: nosuch. Available: linux, other", Projects.checkSources("[\"linux\",\"nosuch\"]"));
    }

    @Test
    void findFilesUnknownSourceIsError() throws Exception {
        seed();
        assertTrue(run("find_files", "main", "--source", "nosuch").contains("Unknown source: nosuch. Available: linux, other"));
        assertTrue(run("find_files", "*.c", "--source", "linux,nosuch").contains("Unknown source: nosuch"));
        String ok = run("find_files", "*.c", "--source", "linux");
        assertFalse(ok.contains("Unknown source"), ok);
        assertTrue(ok.contains("linux/drivers/net/a.c"), ok);
        String arr = run("find_files", "*.c", "--source", "linux,other");
        assertTrue(arr.contains("other/main.c") && arr.contains("linux/drivers/net/a.c"), arr);
        assertTrue(run("find_files", "Kconfig*").contains("linux/Kconfig"));
    }

    @Test
    void searchAndCountUnknownSourceIsError() throws Exception {
        for (String cmd : new String[] {"search", "count"}) {
            String out = run(cmd, "foo", "--source", "nosuch");
            assertTrue(out.contains("Unknown source: nosuch. Available: linux, other"), cmd + ": " + out);
            out = run(cmd, "foo", "--source", "linux,nosuch");
            assertTrue(out.contains("Unknown source: nosuch"), cmd + ": " + out);
            // known source / no source: no source error (result depends on Meilisearch state)
            assertFalse(run(cmd, "foo", "--source", "linux").contains("Unknown source"));
            assertFalse(run(cmd, "foo").contains("Unknown source"));
        }
    }
}
