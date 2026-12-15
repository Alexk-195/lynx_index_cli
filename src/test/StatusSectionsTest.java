// @file_purpose Tests for the status command sections: database details, capped/exact table counts, checks, sync, exit code (ticket 1730)
// @keywords status sections tables exact capped checks PASS FAIL db_info db_stats doctor
import lynxindex.*;
import lynxindex.status.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class StatusSectionsTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Path dbPath;

    @BeforeEach
    void setUp() throws Exception {
        dbPath = tempDir.resolve("test.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable, deterministic
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
    }

    @AfterEach
    void tearDown() {
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private void exec(String sql) throws Exception {
        try (Statement st = Database.getConnection().createStatement()) { st.execute(sql); }
    }

    // ---- removed commands -------------------------------------------------

    @Test
    void removedCommandsAreGone() {
        for (String name : new String[]{"doctor", "db_info", "db_stats"}) {
            assertNull(cli.getCommandRegistry().findCommand(name), name + " must be removed");
        }
    }

    // ---- command level (ex doctor / db_info / db_stats) -------------------

    @Test
    void default_showsChecksAndFailsWhenMeiliDown() {
        String out = run("status");
        assertTrue(out.contains("DB schema") && out.contains("SQLite FTS5") && out.contains("Meili reachable"), out);
        assertTrue(out.contains("FAIL"), out);
        assertEquals(1, cli.getExitCode(), "FAIL check must give non-zero exit code");
    }

    @Test
    void default_doesNotListTablesOrDetails() {
        String out = run("status");
        assertFalse(out.contains("Node types:"), out);
        assertFalse(out.contains("TOTAL:"), out);
    }

    @Test
    void details_showsNodeTypesStatesAndProjects() throws Exception {
        exec("INSERT INTO projects (name, path) VALUES ('myproject', '/tmp/myproject')");
        String out = run("status", "--details", "true");
        assertTrue(out.contains("SQLite"), out);
        assertTrue(out.contains("myproject") && out.contains("/tmp/myproject"), out);
        assertTrue(out.contains("Node types:") && out.contains("file") && out.contains("dir"), out);
        assertTrue(out.contains("Index states:") && out.contains("pending") && out.contains("indexed"), out);
        assertFalse(out.contains("Relation kinds:"), out);
        assertFalse(out.contains("node_relations"), out);
    }

    @Test
    void tables_listsCountsTotalAndExcludesShadowTables() throws Exception {
        exec("INSERT INTO projects (name, path) VALUES ('test_proj', '/tmp/test')");
        String out = run("status", "--tables", "true");
        assertTrue(out.contains("node_types:") && out.contains("index_states:"), out);
        assertTrue(out.contains("TOTAL:"), out);
        assertFalse(out.contains("nodes_fts_data"), out);
        assertFalse(out.contains("nodes_fts_idx"), out);
        String line = java.util.Arrays.stream(out.split("\n")).filter(l -> l.contains("projects:")).findFirst().orElse("");
        assertTrue(line.trim().endsWith("1"), "projects must have 1 row: " + line);
        String exact = run("status", "--tables", "true", "--exact", "true");
        assertTrue(exact.contains("(exact)"), exact);
    }

    @Test
    void unknownSource_isError() {
        String out = run("status", "--source", "nope");
        assertTrue(out.contains("unknown source 'nope'"), out);
        assertEquals(1, cli.getExitCode());
    }

    // ---- section classes ---------------------------------------------------

    @Test
    void tablesSection_cappedVersusExact() throws Exception {
        Connection conn = Database.getConnection();
        exec("CREATE TABLE big_t (x INTEGER)");
        exec("WITH RECURSIVE c(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM c WHERE i < "
            + (StatusTablesSection.CAP + 50) + ") INSERT INTO big_t SELECT i FROM c");
        StatusTablesSection.TableCount capped = find(StatusTablesSection.collect(conn, false), "big_t");
        assertTrue(capped.capped());
        assertEquals(StatusTablesSection.CAP, capped.count());
        assertEquals(">" + StatusTablesSection.CAP, capped.display());
        StatusTablesSection.TableCount exact = find(StatusTablesSection.collect(conn, true), "big_t");
        assertFalse(exact.capped());
        assertEquals(StatusTablesSection.CAP + 50, exact.count());
    }

    private static StatusTablesSection.TableCount find(StatusTablesSection.Result r, String name) {
        return r.tables().stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void databaseSection_filtersSources() throws Exception {
        exec("INSERT INTO projects (name, path) VALUES ('a', '/tmp/a')");
        exec("INSERT INTO projects (name, path) VALUES ('b', '/tmp/b')");
        Connection conn = Database.getConnection();
        assertEquals(2, StatusDatabaseSection.collect(conn, false, null).sources().size());
        StatusDatabaseSection.Result r = StatusDatabaseSection.collect(conn, false, Set.of("b"));
        assertEquals(1, r.sources().size());
        assertTrue(r.schemaMatches());
        assertTrue(r.nodeTypes().isEmpty(), "details not requested");
    }

    @Test
    void checksSection_warnsOnNoSources_failsWhenUnreachable() {
        LynxIndexConfiguration cfg = cli.getConfig();
        MeiliClient meili = new MeiliClient(cfg.meili_host, null);
        StatusChecksSection.Result r = StatusChecksSection.collect(Database.getConnection(), cfg, 0, meili, false);
        assertTrue(r.fails() >= 1);
        assertTrue(r.warns() >= 1);
        assertTrue(r.summary().contains("FAILED"));
        assertTrue(r.checks().stream().anyMatch(c -> c.name().equals("Indexed sources") && c.status().equals("WARN")));
    }

    @Test
    void syncSection_statesWithoutMeili() {
        LynxIndexConfiguration cfg = cli.getConfig();
        MeiliClient meili = new MeiliClient(cfg.meili_host, null);
        assertEquals(StatusSyncSection.State.NO_SOURCES,
            StatusSyncSection.collect(cfg, meili, true, List.of()).state());
        List<Projects.SourceSummary> one = List.of(new Projects.SourceSummary("a", "/a", 1, 2, null));
        assertEquals(StatusSyncSection.State.MEILI_UNREACHABLE,
            StatusSyncSection.collect(cfg, meili, false, one).state());
    }

    @Test
    void syncResult_allOkDetectsMismatch() {
        var ok = new StatusSyncSection.Result(StatusSyncSection.State.COMPARED,
            List.of(new StatusSyncSection.Row("a", 3, 3)), null);
        var bad = new StatusSyncSection.Result(StatusSyncSection.State.COMPARED,
            List.of(new StatusSyncSection.Row("a", 3, 2)), null);
        assertTrue(ok.allOk());
        assertFalse(bad.allOk());
    }
}
