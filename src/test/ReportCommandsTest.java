// @file_purpose CLI tests for report_add, report_list, report_run, report_delete: store, list, run by id and name equals the SQL run directly, rejections, limits and MCP exposure (ticket 2820)
// @keywords ReportCommandsTest report_add report_list report_run report_delete run by id name params JSON MCP tools reports table limit
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class ReportCommandsTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'src', '/x')");
            st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path, size_bytes, mtime) VALUES "
                + "(9, 1, 2, 2, 'src', NULL, 1), (10, 1, 1, 2, 'src/a/Foo.java', 300, 1), (11, 1, 1, 2, 'src/a/Bar.c', 5000, 1)");
        }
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

    private static final String BIG = "SELECT path, size_bytes FROM v_files WHERE source = :source AND size_bytes >= :min ORDER BY path";

    private String addBig(String name) {
        return run("report_add", name, "--description", "Big files of a source", "--sql", BIG, "--params", "source,min:int");
    }

    @Test
    void addListRunDelete() {
        String added = addBig("big_files");
        assertTrue(added.contains("Report 1 'big_files' stored"), added);

        String list = run("report_list");
        assertTrue(list.contains("1 | big_files | Big files of a source | params: source,min:int") && list.contains("(1 report)"), list);
        assertFalse(list.contains("SELECT"), "sql hidden by default: " + list);
        assertTrue(run("report_list", "--sql", "true").contains("FROM v_files"));

        String byId = run("report_run", "1", "--params", "source=src,min=1000");
        String byName = run("report_run", "big_files", "--params", "source=src,min=1000");
        assertEquals(byId, byName);
        assertTrue(byId.contains("src/a/Bar.c") && !byId.contains("Foo.java") && byId.contains("(1 row"), byId);

        String del = run("report_delete", "big_files");
        assertTrue(del.contains("deleted"), del);
        assertTrue(run("report_list").contains("no reports"));
        assertTrue(run("report_run", "1").contains("No report '1'"));
    }

    @Test
    void runByIdReturnsSameRowsAsTheSqlOnTheViews() {
        addBig("big_files");
        String viaReport = run("report_run", "1", "--params", "source=src,min=0");
        String direct = run("db_query",
            "SELECT path, size_bytes FROM v_files WHERE source = 'src' AND size_bytes >= 0 ORDER BY path");
        assertEquals(direct, viaReport);
        assertTrue(viaReport.contains("(2 rows"), viaReport);
    }

    @Test
    void addRejectsBadReportsWithTheReasonAndStoresNothing() {
        String[][] bad = {
            {"r1", "SELECT * FROM nodes", ""},
            {"r2", "SELECT * FROM reports", ""},
            {"r3", "SELECT * FROM pragma_table_info('nodes')", ""},
            {"r4", "DELETE FROM nodes", ""},
            {"r5", "SELECT 1; SELECT 2", ""},
            {"r6", "SELECT load_extension('x')", ""},
            {"r7", "SELECT * FROM v_files WHERE source = :s", ""},          // undeclared
            {"r8", "SELECT * FROM v_files", "s"},                            // declared, unused
            {"r9", "SELECT nonexistent FROM v_files", ""},
        };
        for (String[] b : bad) {
            String out = run("report_add", b[0], "--description", "d", "--sql", b[1], "--params", b[2]);
            assertTrue(out.contains("Rejected:") || out.contains("SQL error"), b[1] + " -> " + out);
        }
        assertTrue(run("report_list").contains("no reports"));
        assertTrue(run("report_add", "9", "--description", "d", "--sql", "SELECT 1 FROM v_files").contains("Rejected: name must match"));
        assertTrue(run("report_add", "ok", "--description", " ", "--sql", "SELECT 1 FROM v_files").contains("Rejected: description"));
    }

    @Test
    void duplicateNameAndCountLimit() throws Exception {
        assertTrue(run("report_add", "one", "--description", "d", "--sql", "SELECT 1 FROM v_files").contains("stored"));
        assertTrue(run("report_add", "one", "--description", "d", "--sql", "SELECT 2 FROM v_files").contains("exists"));
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < " + Reports.MAX_REPORTS + ") "
                + "INSERT OR IGNORE INTO reports (name, description, sql, created) SELECT 'f' || x, 'd', 'SELECT 1', 0 FROM c");
        }
        assertTrue(run("report_add", "overflow", "--description", "d", "--sql", "SELECT 1 FROM v_files").contains("too many reports"));
    }

    @Test
    void runRefusesBadParams() {
        addBig("big_files");
        assertTrue(run("report_run", "1").contains("missing parameter"));
        assertTrue(run("report_run", "1", "--params", "source=src,min=1 OR 1=1").contains("must be an integer"));
        assertTrue(run("report_run", "1", "--params", "source=src,min=1,zzz=2").contains("unknown parameter"));
        assertTrue(run("report_run", "1", "--params", "not-a-pair").contains("name=value"));
        assertTrue(run("report_run", "1", "--params", "source=src,min=1", "--limit", "0").contains("limit must be at least 1"));
    }

    @Test
    void tamperedStoredReportIsRefusedAtRun() throws Exception {
        // A row that bypassed report_add (direct DB write) is still validated when it runs.
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO reports (name, description, sql, created) VALUES ('evil', 'x', 'SELECT sql FROM sqlite_master', 0)");
        }
        String out = run("report_run", "evil");
        assertTrue(out.contains("Rejected:"), out);
        assertFalse(out.contains("CREATE TABLE"), out);
    }
}
