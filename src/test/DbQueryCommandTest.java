// @file_purpose Tests for the read-only db_query command: SELECT table output, elements join, rejections, limit flag, error path
// @keywords db_query SELECT read-only Rejected limit footer elements nodes ATTACH multi-statement SQL error-handling
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class DbQueryCommandTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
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

    private String run(String sql) {
        baos.reset();
        cli.initializeArgs(new String[]{"db_query", sql});
        cli.runNonInteractive();
        return baos.toString();
    }

    @Test
    void selectPrintsHeaderRowsAndCountFooter() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("CREATE TABLE test_tbl (id INTEGER, name TEXT)");
            st.execute("INSERT INTO test_tbl VALUES (1, 'alpha')");
            st.execute("INSERT INTO test_tbl VALUES (2, 'beta')");
        }

        String output = run("SELECT id, name FROM test_tbl ORDER BY id");

        assertTrue(output.contains("id") && output.contains("name"), "header:\n" + output);
        assertTrue(output.contains("alpha") && output.contains("beta"), "rows:\n" + output);
        assertTrue(output.contains("(2 rows; limit 200 not hit)"), "footer:\n" + output);
    }

    @Test
    void selectEmptyTablePrintsHeaderAndZeroRows() throws Exception {
        String output = run("SELECT id FROM chunks");
        assertTrue(output.contains("id"), output);
        assertTrue(output.contains("(0 rows;"), output);
    }

    @Test
    void elementsJoinedToNodes() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'src', '/x')");
            st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (10, 1, 1, 2, 'src/a/Foo.java')");
            st.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            st.execute("INSERT INTO elements (id, file_id, kind, qualified_name, start_line, end_line) VALUES "
                + "(100, 10, 'cls', 'a.Foo', 1, 20)");
        }
        String output = run("SELECT e.qualified_name, e.kind, n.path, e.start_line, e.end_line FROM elements e "
            + "JOIN nodes n ON n.id = e.file_id WHERE e.kind = 'cls' AND e.qualified_name = 'a.Foo'");
        assertTrue(output.contains("a.Foo") && output.contains("cls") && output.contains("src/a/Foo.java"), output);
        assertTrue(output.contains("(1 row; limit 200 not hit)"), output);
    }

    @Test
    void limitFlagCutsAndReports() {
        String sql = "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 50) SELECT x FROM c";
        baos.reset();
        cli.initializeArgs(new String[]{"db_query", sql, "--limit", "5"});
        cli.runNonInteractive();
        String output = baos.toString();
        assertTrue(output.contains("(5 rows; limit 5 hit, more rows exist"), output);
        baos.reset();
        cli.initializeArgs(new String[]{"db_query", sql, "--limit", "0"});
        cli.runNonInteractive();
        assertTrue(baos.toString().contains("Rejected: limit must be at least 1"), baos.toString());
    }

    @Test
    void writesAndOtherStatementsAreRejectedAndChangeNothing() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
        }
        for (String sql : new String[]{
                "INSERT INTO parsers (name) VALUES ('x@1')", "UPDATE parsers SET name = 'q'", "DELETE FROM parsers",
                "DROP TABLE parsers", "CREATE TABLE zz (a)", "ATTACH DATABASE ':memory:' AS m", "DETACH DATABASE m",
                "PRAGMA query_only = OFF", "SELECT load_extension('/tmp/x.so')", "SELECT 1; SELECT 2",
                "SELECT 1; DROP TABLE parsers"}) {
            String output = run(sql);
            assertTrue(output.contains("Rejected:"), sql + " -> " + output);
        }
        try (Statement st = Database.getConnection().createStatement();
             var rs = st.executeQuery("SELECT name FROM parsers")) {
            assertTrue(rs.next());
            assertEquals("java@1", rs.getString(1));
            assertFalse(rs.next(), "no row added or removed");
        }
    }

    @Test
    void sqlErrorReportedCleanly() {
        String output = run("SELECT * FROM nonexistent_table_xyz");

        assertTrue(output.contains("SQL error"), output);
        assertFalse(output.contains("SQLException"), output);
        assertFalse(output.contains("at lynxindex"), output);
    }
}
