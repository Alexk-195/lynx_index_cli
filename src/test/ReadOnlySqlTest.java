// @file_purpose Tests for ReadOnlySql: guard rejections, engine-level read-only protections on the real connection, row limit, timeout, cell truncation
// @keywords ReadOnlySql check Rejected openReadOnly ATTACH load_extension query_only zeroblob row limit timeout cross join truncation elements nodes
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ReadOnlySqlTest {

    @TempDir
    Path tempDir;

    private String db;

    @BeforeEach
    void setUp() throws Exception {
        db = tempDir.resolve("t.db").toString();
        Database.initialize(new LynxIndexConfiguration(), db);
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'src', '/x')");
            st.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES "
                + "(10, 1, NULL, 1, 2, 'src/a/Foo.java'), (11, 1, NULL, 1, 2, 'src/b/Bar.java')");
            st.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            st.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, return_type, start_line, end_line, doc_text) VALUES "
                + "(100, 10, NULL, 'cls', 'a.Foo', NULL, 1, 20, 'Foo class doc'),"
                + "(101, 10, 100, 'mth', 'a.Foo.run()', 'void', 5, 8, NULL),"
                + "(102, 10, 100, 'mth', 'a.Foo.stop()', 'void', 9, 12, NULL),"
                + "(103, 11, NULL, 'cls', 'b.Bar', NULL, 1, 4, NULL)");
        }
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static void assertRejected(String sql, String needle) {
        ReadOnlySql.Rejected e = assertThrows(ReadOnlySql.Rejected.class, () -> ReadOnlySql.check(sql), sql);
        assertTrue(e.getMessage().toUpperCase().contains(needle.toUpperCase()),
            "message for [" + sql + "] should mention " + needle + ": " + e.getMessage());
    }

    // ---- string guard ----

    @Test
    void guard_acceptsSelectAndWith() throws Exception {
        assertEquals("SELECT 1", ReadOnlySql.check("  SELECT 1;  "));
        assertEquals("select 1", ReadOnlySql.check("select 1 ; -- trailing comment"));
        assertTrue(ReadOnlySql.check("WITH x AS (SELECT 1 AS a) SELECT a FROM x").startsWith("WITH"));
        assertTrue(ReadOnlySql.check("/* c */ SELECT 'a;b', \"c;d\" FROM nodes WHERE path LIKE '%insert%'").contains("'a;b'"));
        assertTrue(ReadOnlySql.check("SELECT replace(path, 'a', 'b') FROM nodes").contains("replace("));
        assertTrue(ReadOnlySql.check("SELECT n.path FROM nodes n WHERE n.update_x IS NULL OR 1").contains("nodes"));
        assertTrue(ReadOnlySql.check("SELECT [delete] FROM t").contains("[delete]"));
    }

    @Test
    void guard_rejectsWritesDdlAndAdmin() {
        assertRejected("INSERT INTO parsers (name) VALUES ('x')", "INSERT");
        assertRejected("UPDATE nodes SET path = 'x'", "UPDATE");
        assertRejected("DELETE FROM nodes", "DELETE");
        assertRejected("DROP TABLE nodes", "DROP");
        assertRejected("CREATE TABLE z (a)", "CREATE");
        assertRejected("ALTER TABLE nodes ADD COLUMN z", "ALTER");
        assertRejected("ATTACH DATABASE '/tmp/x.db' AS x", "ATTACH");
        assertRejected("DETACH DATABASE x", "DETACH");
        assertRejected("PRAGMA query_only = OFF", "PRAGMA");
        assertRejected("PRAGMA writable_schema = ON", "PRAGMA");
        assertRejected("VACUUM", "VACUUM");
        assertRejected("REPLACE INTO parsers (name) VALUES ('x')", "REPLACE");
        assertRejected("BEGIN", "BEGIN");
        assertRejected("EXPLAIN SELECT 1", "EXPLAIN");
        assertRejected("SELECT load_extension('/tmp/x.so')", "LOAD_EXTENSION");
        assertRejected("SELECT LOAD_EXTENSION ('/tmp/x.so')", "LOAD_EXTENSION");
        assertRejected("WITH x AS (SELECT 1) INSERT INTO parsers (name) SELECT 'a' FROM x", "INSERT");
        assertRejected("WITH x AS (SELECT 1) DELETE FROM nodes", "DELETE");
        assertRejected("WITH x AS (SELECT 1) REPLACE INTO parsers (name) VALUES ('a')", "REPLACE");
        assertRejected("SELECT 1 /* hidden */ ; /* x */ DROP TABLE nodes", "single statement");
    }

    @Test
    void guard_rejectsMultipleStatementsAndEmpty() {
        assertRejected("SELECT 1; SELECT 2", "single statement");
        assertRejected("SELECT 1;;SELECT 2", "single statement");
        assertRejected("SELECT 1; -- c\nSELECT 2", "single statement");
        assertRejected("", "empty");
        assertRejected("   ", "empty");
        assertRejected("-- only a comment", "empty");
        assertRejected("SELECT 'unterminated", "unterminated");
        assertRejected("SELECT 1 " + "x".repeat(ReadOnlySql.MAX_SQL_CHARS), "too long");
    }

    // ---- engine level: the guard is bypassed, the connection itself must refuse ----

    private static String outcome(Statement s, String sql) {
        try {
            s.execute(sql);
            return "OK (executed)";
        } catch (SQLException e) {
            return "FAIL: " + e.getMessage();
        }
    }

    @Test
    void engine_refusesWritesAttachPragmaAndExtensionsWithoutTheGuard() throws Exception {
        try (Connection c = ReadOnlySql.openReadOnly(db); Statement s = c.createStatement()) {
            String other = tempDir.resolve("other.db").toString().replace("'", "''");
            assertTrue(outcome(s, "INSERT INTO parsers (name) VALUES ('z@1')").startsWith("FAIL"));
            assertTrue(outcome(s, "UPDATE nodes SET path = 'x'").startsWith("FAIL"));
            assertTrue(outcome(s, "DELETE FROM nodes").startsWith("FAIL"));
            assertTrue(outcome(s, "DROP TABLE chunks").startsWith("FAIL"));
            assertTrue(outcome(s, "CREATE TABLE zz (a INTEGER)").startsWith("FAIL"));
            assertTrue(outcome(s, "ATTACH DATABASE '" + other + "' AS o").startsWith("FAIL"));
            assertTrue(outcome(s, "ATTACH DATABASE ':memory:' AS o").startsWith("FAIL"));
            assertFalse(Files.exists(tempDir.resolve("other.db")), "ATTACH must not create a file");
            assertTrue(outcome(s, "ATTACH DATABASE '" + db.replace("'", "''") + "' AS o").startsWith("FAIL"),
                "ATTACH of an existing database file must fail too");
            assertTrue(outcome(s, "SELECT load_extension('/nonexistent/ext.so')").startsWith("FAIL"));
            outcome(s, "PRAGMA query_only = OFF");
            assertTrue(outcome(s, "INSERT INTO parsers (name) VALUES ('z@1')").startsWith("FAIL"),
                "read-only open mode survives PRAGMA query_only = OFF");
            assertTrue(outcome(s, "PRAGMA journal_mode = DELETE").startsWith("FAIL")
                    || outcome(s, "SELECT count(*) FROM parsers").startsWith("OK"),
                "connection stays usable");
        }
        try (Statement st = Database.getConnection().createStatement();
             var rs = st.executeQuery("SELECT count(*) FROM parsers")) {
            assertEquals(1, rs.getInt(1), "main database untouched");
        }
    }

    @Test
    void engine_limitsValueLength() throws Exception {
        try (Connection c = ReadOnlySql.openReadOnly(db); Statement s = c.createStatement()) {
            assertTrue(outcome(s, "SELECT length(zeroblob(1000000000))").startsWith("FAIL"));
        }
    }

    @Test
    void openReadOnly_rejectsMemoryDatabase() {
        assertThrows(SQLException.class, () -> ReadOnlySql.openReadOnly(":memory:"));
    }

    // ---- run: results, limit, timeout, truncation ----

    @Test
    void run_elementsJoinedToNodes() throws Exception {
        String out = ReadOnlySql.run(db,
            "SELECT e.qualified_name, e.kind, n.path FROM elements e JOIN nodes n ON n.id = e.file_id "
            + "WHERE e.parent_id = (SELECT id FROM elements WHERE qualified_name = 'a.Foo') ORDER BY e.start_line",
            ReadOnlySql.DEFAULT_LIMIT);
        List<String> lines = out.lines().toList();
        assertTrue(lines.get(0).startsWith("qualified_name"), out);
        assertTrue(lines.get(0).contains("kind") && lines.get(0).contains("path"), out);
        assertTrue(lines.get(1).startsWith("-"), out);
        assertTrue(lines.get(2).contains("a.Foo.run()") && lines.get(2).contains("mth") && lines.get(2).contains("src/a/Foo.java"), out);
        assertTrue(lines.get(3).contains("a.Foo.stop()"), out);
        assertEquals("(2 rows; limit 200 not hit)", lines.get(4), out);
    }

    @Test
    void run_zeroAndOneRowFooter() throws Exception {
        assertTrue(ReadOnlySql.run(db, "SELECT * FROM chunks", 200).endsWith("(0 rows; limit 200 not hit)"));
        assertTrue(ReadOnlySql.run(db, "SELECT 1 AS one", 200).endsWith("(1 row; limit 200 not hit)"));
        assertTrue(ReadOnlySql.run(db, "SELECT NULL AS n", 200).contains("NULL"));
    }

    @Test
    void run_rowLimitIsReportedWhenHit() throws Exception {
        String out = ReadOnlySql.run(db,
            "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 5000) SELECT x FROM c", 10);
        assertEquals(10 + 3, out.lines().count(), out);
        assertTrue(out.contains("(10 rows; limit 10 hit, more rows exist"), out);
        String exact = ReadOnlySql.run(db, "SELECT 1 UNION ALL SELECT 2", 2);
        assertTrue(exact.contains("(2 rows; limit 2 not hit)"), "exactly limit rows is not a cut:\n" + exact);
    }

    @Test
    void run_hardCapIs1000AndReported() throws Exception {
        String sql = "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 5000) SELECT x FROM c";
        String out = ReadOnlySql.run(db, sql, 5000);
        assertTrue(out.contains("(1000 rows; limit 1000 hit, more rows exist"), out);
        assertTrue(out.contains("requested limit capped to 1000"), out);
        assertThrows(ReadOnlySql.Rejected.class, () -> ReadOnlySql.run(db, "SELECT 1", 0));
    }

    @Test
    void run_defaultLimit200() throws Exception {
        String out = ReadOnlySql.run(db,
            "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 500) SELECT x FROM c",
            ReadOnlySql.DEFAULT_LIMIT);
        assertTrue(out.contains("(200 rows; limit 200 hit"), out);
    }

    @Test
    void run_longCellIsTruncatedWithNote() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("UPDATE elements SET doc_text = '" + "w".repeat(5000) + "\nsecond line' WHERE id = 100");
        }
        String out = ReadOnlySql.run(db, "SELECT id, doc_text FROM elements WHERE id = 100", 200);
        String row = out.lines().skip(2).findFirst().orElseThrow();
        assertTrue(row.length() < ReadOnlySql.CELL_WIDTH + 20, "row cut: " + row.length());
        assertTrue(row.endsWith("..."), row);
        assertTrue(out.contains("note: 1 cell(s) cut at 200 characters"), out);
        String multi = ReadOnlySql.run(db, "SELECT 'a' || char(10) || 'b' AS t", 200);
        assertEquals(1, multi.lines().filter(l -> l.startsWith("a")).count(), "newline escaped, one line per row:\n" + multi);
        assertTrue(multi.contains("a\\nb"), multi);
    }

    @Test
    void run_runawayCrossJoinIsStoppedByTimeout() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 3000) "
                + "INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) SELECT 10, x, x + 1, x, x FROM c");
        }
        long t0 = System.nanoTime();
        SQLException e = assertThrows(SQLException.class, () -> ReadOnlySql.run(db,
            "SELECT count(*) FROM chunks a, chunks b, chunks c, chunks d WHERE a.id + b.id + c.id + d.id = -1", 10, 700));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(e.getMessage().contains("timeout"), e.getMessage());
        assertTrue(ms < 4000, "timeout 700 ms must stop the query quickly, took " + ms + " ms");
        // the next query works: the interrupt did not poison anything
        assertTrue(ReadOnlySql.run(db, "SELECT count(*) AS n FROM chunks", 10).contains("3000"));
    }

    @Test
    void run_sqlErrorIsSqlException() {
        assertThrows(SQLException.class, () -> ReadOnlySql.run(db, "SELECT * FROM no_such_table", 10));
    }

    /** Worst case for the second connection: no gate, a writer committing continuously (as refresh does). */
    @Test
    void run_whileWriterCommitsContinuously_neverBusy() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicInteger commits = new java.util.concurrent.atomic.AtomicInteger();
        Thread writer = new Thread(() -> {
            try {
                while (!stop.get()) {
                    Database.writeChunk(() -> {
                        try (Statement st = Database.getConnection().createStatement()) {
                            st.execute("INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) VALUES (10, 1, 2, 1, 1)");
                        }
                    });
                    commits.incrementAndGet();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        writer.start();
        try {
            for (int i = 0; i < 100; i++) {
                String out = ReadOnlySql.run(db, "SELECT count(*) AS n FROM chunks", 10);
                assertTrue(out.contains("(1 row;"), out);
            }
        } finally {
            stop.set(true);
            writer.join(10_000);
        }
        assertTrue(commits.get() > 0, "the writer made progress");
    }
}
