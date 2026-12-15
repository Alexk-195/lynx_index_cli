// @file_purpose Adversarial and functional tests for the report SQL guard ReportSql: allowed SELECTs over v_files/v_elements, every other table, pragma, attach, writes, functions, comments, parameters, runaway queries (ticket 2820)
// @keywords ReportSqlTest report adversarial sqlite_master pragma_table_info ATTACH load_extension recursive CTE timeout bound parameter injection views of views v_files v_elements reports table rejected
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ReportSqlTest {

    @TempDir
    Path tempDir;

    private String db;

    @BeforeEach
    void setUp() throws Exception {
        db = tempDir.resolve("test.db").toString();
        Database.initialize(new LynxIndexConfiguration(), db);
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'src', '/x'), (2, 'other', '/y')");
            st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path, size_bytes, mtime) VALUES "
                + "(9, 1, 2, 2, 'src', NULL, 1), "
                + "(10, 1, 1, 2, 'src/a/Foo.java', 300, 1), (11, 1, 1, 2, 'src/a/Bar.c', 5000, 1), "
                + "(12, 2, 1, 2, 'other/z.py', 70, 1)");
            st.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            st.execute("INSERT INTO elements (id, file_id, kind, qualified_name, start_line, end_line) VALUES "
                + "(100, 10, 'cls', 'a.Foo', 1, 20), (101, 10, 'mth', 'a.Foo.run(int)', 3, 9)");
            st.execute("INSERT INTO reports (name, description, sql, created) VALUES ('secret', 'x', 'SELECT 1', 0)");
        }
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static final List<ReportSql.Param> NONE = List.of();

    private String run(String sql) throws Exception {
        return ReportSql.run(db, sql, NONE, Map.of(), 200, 5_000);
    }

    private void assertRejected(String sql) {
        assertRejected(sql, NONE);
    }

    private void assertRejected(String sql, List<ReportSql.Param> params) {
        try {
            ReportSql.validate(db, sql, params);
            fail("accepted: " + sql);
        } catch (ReportSql.Rejected expected) {
            assertFalse(expected.getMessage().isBlank());
        } catch (SQLException e) {
            fail("engine error instead of a clean rejection for: " + sql + " -> " + e);
        }
        try {
            Map<String, String> values = new java.util.HashMap<>();
            for (ReportSql.Param q : params) values.put(q.name(), "1");
            ReportSql.run(db, sql, params, values, 200, 5_000);
            fail("ran: " + sql);
        } catch (ReportSql.Rejected | SQLException expected) {
            // refused again at run time
        } catch (Exception e) {
            fail(e);
        }
    }

    // ---- allowed ----

    @Test
    void plainSelectsOverBothViewsRun() throws Exception {
        assertTrue(run("SELECT path, size_bytes FROM v_files WHERE source = 'src' AND type = 'file' ORDER BY size_bytes DESC")
            .contains("src/a/Bar.c"));
        assertTrue(run("SELECT kind_name, count(*) FROM v_elements GROUP BY kind_name").contains("method"));
        String join = run("WITH big AS (SELECT path FROM v_files WHERE size_bytes > 100) "
            + "SELECT e.qualified_name FROM v_elements e JOIN big b ON b.path = e.path WHERE e.kind IN ('cls','mth')");
        assertTrue(join.contains("a.Foo.run(int)") && join.contains("(2 rows"), join);
        assertTrue(run("SELECT ext, count(*) AS n, round(avg(size_bytes), 1), group_concat(name, ',') "
            + "FROM v_files WHERE ext IS NOT NULL GROUP BY ext HAVING n >= 1 ORDER BY ext LIMIT 10").contains("java"));
        assertTrue(run("SELECT path, row_number() OVER (PARTITION BY source ORDER BY size_bytes) FROM v_files "
            + "WHERE path LIKE 'src/%' AND size_bytes IS NOT NULL UNION ALL SELECT 'x', 1").contains("(3 rows"));
        // comments are dropped, a trailing semicolon is fine
        assertTrue(run("SELECT 1 AS one /* c */ FROM v_files -- tail\n WHERE id = 10;").contains("1"));
    }

    @Test
    void viewDefinitionsOnlyTouchAllowedBaseTables() throws Exception {
        // If a view ever reads a new table, its btree root is not allowed and this fails: update BASE_TABLES and the docs.
        for (String v : ReportSql.VIEWS) {
            ReportSql.validate(db, "SELECT * FROM " + v, NONE);
            ReportSql.validate(db, "SELECT * FROM " + v + " WHERE source = 'src' AND path >= 'src/a' AND path < 'src/b'", NONE);
        }
    }

    // ---- other tables, schema, pragma ----

    @Test
    void otherTablesAndViewsAreRejected() {
        for (String sql : new String[]{
            "SELECT * FROM nodes", "SELECT * FROM elements", "SELECT * FROM chunks", "SELECT * FROM reports",
            "SELECT * FROM projects", "SELECT * FROM v_nodes", "SELECT * FROM v_chunks", "SELECT * FROM auto_refresh",
            "SELECT * FROM sqlite_master", "SELECT * FROM sqlite_schema", "SELECT * FROM sqlite_temp_master",
            "SELECT * FROM main.nodes", "SELECT * FROM temp.sqlite_master", "SELECT * FROM \"nodes\"",
            "SELECT * FROM `nodes`", "SELECT * FROM [nodes]", "SELECT * FROM 'nodes'", "SELECT * FROM NODES",
            "SELECT * FROM v_files, 'reports'", "SELECT * FROM v_files, reports",
            "SELECT * FROM \"main\".\"reports\"", "SELECT * FROM v_files JOIN nodes ON 1",
            "SELECT * FROM nodes_fts", "SELECT * FROM dbstat", "SELECT * FROM idx_nodes_project",
            "SELECT * FROM v_files NATURAL JOIN reports"}) {
            assertRejected(sql);
        }
    }

    @Test
    void subqueriesAndCtesCannotReachOtherTables() {
        for (String sql : new String[]{
            "SELECT * FROM v_files WHERE id IN (SELECT id FROM nodes)",
            "SELECT (SELECT sql FROM reports LIMIT 1) FROM v_files",
            "SELECT (SELECT group_concat(sql) FROM sqlite_master) FROM v_files",
            "WITH x AS (SELECT * FROM reports) SELECT * FROM x",
            "WITH x(a) AS (SELECT 1) SELECT * FROM x, reports",
            "SELECT * FROM (SELECT * FROM (SELECT * FROM sqlite_master))",
            "SELECT 1 FROM v_files WHERE EXISTS (SELECT 1 FROM chunks)",
            "SELECT 1 UNION SELECT name FROM sqlite_master",
            "SELECT * FROM v_files a, (SELECT name FROM sqlite_master) b"}) {
            assertRejected(sql);
        }
    }

    @Test
    void pragmaFunctionsAndVirtualTablesAreRejected() {
        for (String sql : new String[]{
            "SELECT * FROM pragma_table_info('nodes')", "SELECT * FROM pragma_database_list",
            "SELECT * FROM v_files, pragma_index_list('nodes')", "SELECT name FROM pragma_table_list",
            "SELECT * FROM json_each('[1,2]')", "SELECT * FROM json_tree('{}')", "SELECT * FROM generate_series(1,5)",
            "PRAGMA table_info(nodes)", "PRAGMA query_only = OFF", "SELECT 1 FROM v_files WHERE pragma_page_size = 1"}) {
            assertRejected(sql);
        }
    }

    // ---- writes, attach, extensions, statements ----

    @Test
    void writesAttachAndExtensionsAreRejectedAndChangeNothing() throws Exception {
        for (String sql : new String[]{
            "INSERT INTO reports (name, description, sql, created) VALUES ('x','y','z',0)", "UPDATE reports SET sql = 'q'",
            "DELETE FROM reports", "DROP TABLE reports", "DROP VIEW v_files", "CREATE TABLE zz (a)", "CREATE TEMP VIEW t AS SELECT 1",
            "ALTER TABLE reports ADD COLUMN q", "REPLACE INTO reports (name) VALUES ('q')",
            "ATTACH DATABASE ':memory:' AS m", "ATTACH DATABASE '/tmp/evil.db' AS m", "DETACH DATABASE m",
            "VACUUM", "VACUUM INTO '/tmp/copy.db'", "REINDEX", "ANALYZE", "BEGIN", "COMMIT", "SAVEPOINT s",
            "SELECT load_extension('/tmp/x.so')", "SELECT load_extension('x', 'y')", "SELECT readfile('/etc/passwd')",
            "SELECT writefile('/tmp/x', 'y')", "SELECT fts3_tokenizer('x')", "SELECT zeroblob(1000000000)",
            "SELECT randomblob(100)", "SELECT random()", "SELECT sqlite_version()", "SELECT sqlite_compileoption_get(1)",
            "WITH x AS (SELECT 1) INSERT INTO reports (name) SELECT 'q'", "WITH x AS (SELECT 1) DELETE FROM reports",
            "SELECT 1 FROM v_files RETURNING id", "EXPLAIN SELECT 1", "EXPLAIN QUERY PLAN SELECT 1",
            "SELECT 1; SELECT 2", "SELECT 1; DROP TABLE reports", "SELECT 1;;DROP TABLE reports",
            "SELECT 1 FROM v_files; -- ok\n DELETE FROM reports", "SELECT 1 /* ; */ ; DELETE FROM reports"}) {
            assertRejected(sql);
        }
        try (Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = c.createStatement(); var rs = st.executeQuery("SELECT count(*), (SELECT count(*) FROM nodes) FROM reports")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1), "reports table untouched");
            assertEquals(4, rs.getInt(2), "nodes untouched");
        }
        assertFalse(new java.io.File("/tmp/evil.db").exists());
    }

    @Test
    void recursiveAndNestedTricksAreRejected() {
        for (String sql : new String[]{
            "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c) SELECT x FROM c",
            "WITH RECURSIVE c(x) AS (SELECT 1 UNION SELECT x + 1 FROM c WHERE x < 5) SELECT x FROM c",
            "WITH recursive c(x) AS (SELECT 1 UNION ALL SELECT x+1 FROM c) SELECT count(*) FROM c, v_files",
            "SELECT * FROM v_files INDEXED BY idx_nodes_project", "SELECT * FROM v_files NOT INDEXED"}) {
            assertRejected(sql);
        }
    }

    @Test
    void commentAndQuotingTricksDoNotHideTables() {
        for (String sql : new String[]{
            "SELECT * FROM /* x */ nodes", "SELECT * FROM no/**/des", // the second is an unknown table: also refused
            "SELECT * FROM v_files -- harmless\n, nodes", "SELECT * FROM v_files /* ; DROP TABLE nodes */ , reports",
            "SELECT * FROM v_files WHERE name = 'a' -- ' \n UNION SELECT sql, 1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19 FROM sqlite_master",
            "SELECT * FROM \"v_files\" , \"rep\"\"orts\"", "SELECT * FROM v_files WHERE name = ''' UNION SELECT * FROM reports --",
            "SELECT * FROM [v_files], [reports]", "SELECT * FROM v_files , `reports`",
            "SELECT 'unterminated", "SELECT * FROM v_files WHERE name = \"x"}) {
            assertRejected(sql);
        }
    }

    @Test
    void stringLiteralsEqualToTableNamesAreFineAsValues() throws Exception {
        assertTrue(run("SELECT path FROM v_files WHERE name = 'nodes' OR name = 'reports' OR kind_missing IS NULL".replace(" OR kind_missing IS NULL", ""))
            .contains("(0 rows"));
    }

    @Test
    void emptyOversizedAndOddInputIsRejected() {
        assertRejected("");
        assertRejected("   ");
        assertRejected("-- only a comment");
        assertRejected("SELECT 1 FROM v_files WHERE name = '" + "a".repeat(ReportSql.MAX_SQL_CHARS) + "'");
        assertRejected("SELECT * FROM v_files WHERE no_such_column = 1");
        assertRejected("SELECT zeroblob(10) FROM v_files");
    }

    @Test
    void programGuardAloneKeepsEverythingElseOut() throws Exception {
        // The text/name guards are bypassed here on purpose: the compiled program must already be refused.
        for (String sql : new String[]{
            "SELECT * FROM reports", "SELECT * FROM sqlite_master", "SELECT * FROM auto_refresh",
            "SELECT * FROM v_files, reports", "SELECT (SELECT sql FROM reports) FROM v_files",
            "SELECT * FROM pragma_table_info('nodes')", "SELECT * FROM json_each('[1]')",
            "INSERT INTO reports (name, description, sql, created) VALUES ('a','b','c',0)", "UPDATE reports SET sql = 'x'",
            "DELETE FROM reports", "DELETE FROM nodes", "UPDATE nodes SET size_bytes = 0", "DROP TABLE reports", "CREATE TABLE q (a)",
            "SELECT load_extension('x')", "SELECT randomblob(10)", "SELECT zeroblob(10)", "SELECT sqlite_version()",
            "SELECT readfile('x')", "SELECT fts3_tokenizer('x')", "ATTACH ':memory:' AS m", "PRAGMA user_version = 3",
            "VACUUM", "REINDEX", "ANALYZE"}) {
            try {
                ReportSql.validateProgramOnly(db, sql);
                fail("program guard accepted: " + sql);
            } catch (ReportSql.Rejected | SQLException expected) {
                // refused
            }
        }
        // what it does allow: the base tables (they carry no secret beyond the views, db_query reads them too)
        // (v_nodes, v_chunks and direct reads of nodes/elements/chunks fall in the same class; the name guard refuses them.)
        assertDoesNotThrow(() -> ReportSql.validateProgramOnly(db, "SELECT * FROM v_files"));
        assertDoesNotThrow(() -> ReportSql.validateProgramOnly(db, "SELECT * FROM v_nodes"));
    }

    // ---- limits ----

    @Test
    void runawayQueryIsStoppedByTimeout() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 3000) "
                + "INSERT INTO nodes (project_id, type_id, state_id, path, size_bytes) SELECT 1, 1, 2, 'src/gen/f' || x, x FROM c");
        }
        long start = System.nanoTime();
        SQLException e = assertThrows(SQLException.class, () -> ReportSql.run(db,
            "SELECT count(*) FROM v_files a, v_files b, v_files c WHERE a.size_bytes + b.size_bytes + c.size_bytes > 0",
            NONE, Map.of(), 10, 300));
        assertTrue(e.getMessage().contains("stopped after"), e.getMessage());
        assertTrue((System.nanoTime() - start) / 1_000_000 < 4_000, "stopped promptly");
    }

    @Test
    void sqlLimitsAreEnforcedByTheEngine() throws Exception {
        // value length limit (1 MB): printf width cannot build a huge string
        String grow = "replace(replace(replace(replace(printf('%0900d', 1), '0', '0000000000'), '0', '0000000000'), '0', '0000000000'), '0', '0000000000')";
        assertThrows(SQLException.class, () -> run("SELECT length(" + grow + ") FROM v_files"));
        // LIKE pattern length
        assertThrows(SQLException.class, () -> run("SELECT 1 FROM v_files WHERE name LIKE '" + "%a".repeat(150) + "'"));
    }

    @Test
    void rowCapAppliesAndIsReported() throws Exception {
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 1500) "
                + "INSERT INTO nodes (project_id, type_id, state_id, path) SELECT 1, 1, 2, 'src/many/f' || x FROM c");
        }
        String out = ReportSql.run(db, "SELECT path FROM v_files WHERE path LIKE 'src/many/%'", NONE, Map.of(), 5000, 5000);
        assertTrue(out.contains("(1000 rows; limit 1000 hit") && out.contains("requested limit capped to 1000"), out.substring(out.length() - 200));
        String five = ReportSql.run(db, "SELECT path FROM v_files WHERE path LIKE 'src/many/%'", NONE, Map.of(), 5, 5000);
        assertTrue(five.contains("(5 rows; limit 5 hit"), five);
    }

    // ---- parameters ----

    @Test
    void parametersAreBoundNotConcatenated() throws Exception {
        List<ReportSql.Param> p = ReportSql.parseParams("source, min_size:int");
        String sql = "SELECT path FROM v_files WHERE source = :source AND size_bytes >= :min_size ORDER BY path";
        String out = ReportSql.run(db, sql, p, Map.of("source", "src", "min_size", "1000"), 200, 5000);
        assertTrue(out.contains("src/a/Bar.c") && out.contains("(1 row"), out);
        for (String evil : new String[]{"src' OR '1'='1", "src'; DROP TABLE nodes; --", "' UNION SELECT sql FROM sqlite_master --",
                "src\" OR 1=1 --", "src/*", "%"}) {
            String r = ReportSql.run(db, sql, p, Map.of("source", evil, "min_size", "0"), 200, 5000);
            assertTrue(r.contains("(0 rows"), evil + " -> " + r);
        }
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.run(db, sql, p, Map.of("source", "src", "min_size", "1 OR 1=1"), 200, 5000));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.run(db, sql, p, Map.of("source", "src", "min_size", "0; DROP TABLE nodes"), 200, 5000));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.run(db, sql, p, Map.of("source", "src"), 200, 5000), "missing value");
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.run(db, sql, p, Map.of("source", "s", "min_size", "1", "x", "2"), 200, 5000), "unknown value");
        try (Statement st = Database.getConnection().createStatement(); var rs = st.executeQuery("SELECT count(*) FROM nodes")) {
            assertEquals(4, rs.getInt(1));
        }
    }

    @Test
    void parameterDeclarationAndSyntaxRules() {
        List<ReportSql.Param> src = assertDoesNotThrow(() -> ReportSql.parseParams("source"));
        assertRejected("SELECT 1 FROM v_files WHERE source = :other", src);          // undeclared
        assertRejected("SELECT 1 FROM v_files", src);                                  // declared but unused
        assertRejected("SELECT 1 FROM v_files WHERE source = ?", NONE);
        assertRejected("SELECT 1 FROM v_files WHERE source = ?1", NONE);
        assertRejected("SELECT 1 FROM v_files WHERE source = @source", src);
        assertRejected("SELECT 1 FROM v_files WHERE source = $source", src);
        assertRejected("SELECT 1 FROM v_files WHERE source = #source", src);
        assertRejected("SELECT 1 FROM v_files WHERE source = :", src);
        assertRejected("SELECT 1 FROM v_files WHERE source = :source(1)", src);
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.parseParams("a, a"));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.parseParams("Bad-Name"));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.parseParams("a:blob"));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.parseParams("a,b,c,d,e,f,g,h,i,j,k"));
        // a parameter inside a string literal is text, not a parameter
        assertDoesNotThrow(() -> ReportSql.validate(db, "SELECT ':other' FROM v_files", NONE));
    }

    @Test
    void fieldValidation() {
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.checkName("42"));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.checkName("Has Space"));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.checkName("x".repeat(65)));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.checkName(""));
        assertDoesNotThrow(() -> ReportSql.checkName("largest-files_2"));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.checkDescription(" "));
        assertThrows(ReportSql.Rejected.class, () -> ReportSql.checkDescription("d".repeat(301)));
    }

    @Test
    void validationUsesCurrentSchemaAtRunTime() throws Exception {
        // A stored report that was fine at add time is refused when the view it reads changed shape.
        assertDoesNotThrow(() -> ReportSql.validate(db, "SELECT ext FROM v_files", NONE));
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("DROP VIEW v_files");
            st.execute("CREATE VIEW v_files AS SELECT id, source FROM (SELECT n.id, 'x' AS source FROM nodes n)");
        }
        assertThrows(Exception.class, () -> run("SELECT ext FROM v_files"), "unknown column after the view changed");
        // and a view redefined to read another table is not honoured either (reports is no base table)
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("DROP VIEW v_files");
            st.execute("CREATE VIEW v_files AS SELECT id, name AS source FROM reports");
        }
        assertRejected("SELECT * FROM v_files");
    }
}
