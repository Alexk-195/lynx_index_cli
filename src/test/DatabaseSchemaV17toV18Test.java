// @file_purpose Tests for the v17 to v18 migration and the report views v_files / v_elements: fresh equals migrated definitions, columns, skipped files, folders, derived name/ext/top_dir/depth, query plans (ticket 2810).
// @keywords DatabaseSchemaV17toV18Test v_files v_elements report views migration v18 EXPLAIN QUERY PLAN skipped folders ext top_dir depth kind_name
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV17toV18Test {

    static final List<String> FILE_COLS = List.of("id", "source", "path", "name", "ext", "top_dir", "depth", "parent_path",
        "type", "state", "skip_reason", "size_bytes", "hash", "mtime", "summary", "version", "chunk_count", "element_count",
        "parser", "parse_error");
    static final List<String> ELEMENT_COLS = List.of("id", "source", "path", "kind", "kind_name", "name", "qualified_name",
        "parent_id", "parent_name", "top_level", "start_line", "end_line", "line_count", "return_type", "has_doc",
        "doc_text", "ext", "language");

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private Path fresh(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        return db;
    }

    private Connection open(Path db) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + db);
    }

    private static List<String> columns(Connection c, String view) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_info(" + view + ")")) {
            while (rs.next()) out.add(rs.getString("name"));
        }
        return out;
    }

    private static String viewSql(Connection c, String view) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'view' AND name = '" + view + "'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static int userVersion(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.getInt(1);
        }
    }

    private Path buildV17(String name) throws Exception {
        Path db = fresh(name);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("DROP VIEW v_files");
            s.execute("DROP VIEW v_elements");
            s.execute("PRAGMA user_version = 17");
        }
        return db;
    }

    @Test
    void schemaVersion_is19() {
        assertEquals(23, DatabaseSchema.SCHEMA_VERSION);
    }

    @Test
    void freshDb_hasBothViewsWithContractColumns() throws Exception {
        try (Connection c = open(fresh("fresh.db"))) {
            assertEquals(FILE_COLS, columns(c, "v_files"));
            assertEquals(ELEMENT_COLS, columns(c, "v_elements"));
            assertNotNull(viewSql(c, "v_nodes"));
            assertNotNull(viewSql(c, "v_chunks"));
        }
    }

    @Test
    void migratedDb_hasSameViewDefinitionsAsFresh() throws Exception {
        Path migrated = buildV17("v17.db");
        Database.initialize(new LynxIndexConfiguration(), migrated.toString());
        Database.close();
        try (Connection m = open(migrated); Connection f = open(fresh("fresh.db"))) {
            assertEquals(23, userVersion(m));
            for (String v : List.of("v_files", "v_elements")) {
                assertNotNull(viewSql(m, v));
                assertEquals(viewSql(f, v), viewSql(m, v), v);
            }
            assertEquals(FILE_COLS, columns(m, "v_files"));
            assertEquals(ELEMENT_COLS, columns(m, "v_elements"));
        }
    }

    @Test
    void migration_idempotent() throws Exception {
        Path db = buildV17("v17_twice.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 17");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
    }

    private void seed(Statement s) throws SQLException {
        s.execute("INSERT INTO projects (id, name, path) VALUES (1, 'proj', '/tmp/proj')");
        // type 2 dir, 1 file; state 2 indexed, 5 skipped
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (1, 1, NULL, 2, 2, 'proj')");
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (2, 1, 1, 2, 2, 'proj/src')");
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path, hash, size_bytes, mtime, version, summary)"
            + " VALUES (3, 1, 2, 1, 2, 'proj/src/Main.java', 255, 100, 1700000000, '1.0', 'entry')");
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path, size_bytes, skip_reason)"
            + " VALUES (4, 1, 1, 1, 5, 'proj/big.BIN', 9000000, 'TOO_LARGE')");
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (5, 1, 1, 1, 2, 'proj/Makefile')");
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (6, 1, 1, 1, 2, 'proj/.gitignore')");
        s.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (7, 1, 1, 1, 2, 'proj/a.d/README')");
        s.execute("INSERT INTO chunks (file_id, start_byte, end_byte, start_line, end_line) VALUES (3, 0, 50, 1, 5), (3, 50, 100, 6, 9)");
        s.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
        s.execute("INSERT INTO parsed_files (file_id, parser_id, error) VALUES (3, 1, NULL)");
        s.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, return_type, start_line, end_line, doc_text, doc_start_line, doc_end_line)"
            + " VALUES (1, 3, NULL, 'cls', 'app.Main', NULL, 1, 20, 'doc', 1, 1)");
        s.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, return_type, start_line, end_line)"
            + " VALUES (2, 3, 1, 'mth', 'app.Main.run(int, java.util.List)', 'void', 5, 9)");
        s.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, start_line, end_line)"
            + " VALUES (3, 3, 1, 'mth', 'a::B::go(int)', 10, 10)");
    }

    @Test
    void vFiles_coversFoldersFilesAndSkipped() throws Exception {
        Path db = fresh("data.db");
        try (Connection c = open(db); Statement s = c.createStatement()) {
            seed(s);
            Map<String, Map<String, Object>> rows = new HashMap<>();
            try (ResultSet rs = s.executeQuery("SELECT * FROM v_files")) {
                while (rs.next()) {
                    Map<String, Object> r = new HashMap<>();
                    for (String col : FILE_COLS) r.put(col, rs.getObject(col));
                    rows.put(rs.getString("path"), r);
                }
            }
            assertEquals(7, rows.size());
            Map<String, Object> root = rows.get("proj");
            assertEquals("dir", root.get("type"));
            assertEquals(0, ((Number) root.get("depth")).intValue());
            assertNull(root.get("parent_path"));
            assertNull(root.get("top_dir"));
            assertNull(root.get("ext"));
            Map<String, Object> src = rows.get("proj/src");
            assertEquals("src", src.get("name"));
            assertEquals(1, ((Number) src.get("depth")).intValue());
            assertNull(src.get("top_dir"));
            Map<String, Object> main = rows.get("proj/src/Main.java");
            assertEquals("proj", main.get("source"));
            assertEquals("Main.java", main.get("name"));
            assertEquals("java", main.get("ext"));
            assertEquals("src", main.get("top_dir"));
            assertEquals(2, ((Number) main.get("depth")).intValue());
            assertEquals("proj/src", main.get("parent_path"));
            assertEquals("file", main.get("type"));
            assertEquals("indexed", main.get("state"));
            assertEquals("000000ff", main.get("hash"));
            assertEquals(2, ((Number) main.get("chunk_count")).intValue());
            assertEquals(3, ((Number) main.get("element_count")).intValue());
            assertEquals("java@1", main.get("parser"));
            assertNull(main.get("parse_error"));
            Map<String, Object> big = rows.get("proj/big.BIN");
            assertEquals("skipped", big.get("state"));
            assertEquals("TOO_LARGE", big.get("skip_reason"));
            assertEquals("bin", big.get("ext"));
            assertNull(big.get("hash"));
            assertEquals(0, ((Number) big.get("chunk_count")).intValue());
            assertNull(rows.get("proj/Makefile").get("ext"));
            assertNull(rows.get("proj/.gitignore").get("ext"));
            Map<String, Object> readme = rows.get("proj/a.d/README");
            assertNull(readme.get("ext"), "a dot in a folder name is not an extension");
            assertEquals("README", readme.get("name"));
            assertEquals("a.d", readme.get("top_dir"));
        }
    }

    @Test
    void vElements_derivedColumns() throws Exception {
        Path db = fresh("data2.db");
        try (Connection c = open(db); Statement s = c.createStatement()) {
            seed(s);
            Map<Integer, Map<String, Object>> rows = new HashMap<>();
            try (ResultSet rs = s.executeQuery("SELECT * FROM v_elements")) {
                while (rs.next()) {
                    Map<String, Object> r = new HashMap<>();
                    for (String col : ELEMENT_COLS) r.put(col, rs.getObject(col));
                    rows.put(rs.getInt("id"), r);
                }
            }
            assertEquals(3, rows.size());
            Map<String, Object> cls = rows.get(1);
            assertEquals("class", cls.get("kind_name"));
            assertEquals("Main", cls.get("name"));
            assertEquals("app.Main", cls.get("qualified_name"));
            assertEquals(1, ((Number) cls.get("top_level")).intValue());
            assertEquals(1, ((Number) cls.get("has_doc")).intValue());
            assertEquals(20, ((Number) cls.get("line_count")).intValue());
            assertEquals("java", cls.get("ext"));
            assertEquals("java", cls.get("language"));
            assertEquals("proj", cls.get("source"));
            assertEquals("proj/src/Main.java", cls.get("path"));
            Map<String, Object> mth = rows.get(2);
            assertEquals("method", mth.get("kind_name"));
            assertEquals("run", mth.get("name"));
            assertEquals("app.Main", mth.get("parent_name"));
            assertEquals(0, ((Number) mth.get("top_level")).intValue());
            assertEquals(0, ((Number) mth.get("has_doc")).intValue());
            assertEquals(5, ((Number) mth.get("line_count")).intValue());
            assertEquals("void", mth.get("return_type"));
            assertEquals("go", rows.get(3).get("name"), "C++ separators");
        }
    }

    @Test
    void queryPlans_useIndexesForSourceAndPathFilters() throws Exception {
        Path db = fresh("plan.db");
        try (Connection c = open(db); Statement s = c.createStatement()) {
            c.setAutoCommit(false);
            s.execute("INSERT INTO projects (id, name, path) VALUES (1, 'big', '/x'), (2, 'other', '/y')");
            s.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            try (PreparedStatement n = c.prepareStatement(
                     "INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (?, ?, NULL, 1, 2, ?)");
                 PreparedStatement pf = c.prepareStatement("INSERT INTO parsed_files (file_id, parser_id) VALUES (?, 1)");
                 PreparedStatement e = c.prepareStatement(
                     "INSERT INTO elements (file_id, kind, qualified_name, start_line, end_line) VALUES (?, 'fn', ?, ?, ?)")) {
                for (int i = 1; i <= 20000; i++) {
                    int proj = i % 2 == 0 ? 1 : 2;
                    n.setInt(1, i); n.setInt(2, proj);
                    n.setString(3, (proj == 1 ? "big" : "other") + "/d" + (i % 50) + "/f" + i + ".c");
                    n.addBatch();
                    pf.setInt(1, i); pf.addBatch();
                    for (int k = 0; k < 5; k++) {
                        e.setInt(1, i); e.setString(2, "fn" + k + "(int)"); e.setInt(3, k * 10 + 1); e.setInt(4, k * 10 + 5);
                        e.addBatch();
                    }
                }
                n.executeBatch(); pf.executeBatch(); e.executeBatch();
            }
            c.commit();
            s.execute("ANALYZE");
            // Path filter: unique index on nodes.path, no full scan of nodes or elements.
            for (String q : List.of(
                    "SELECT * FROM v_files WHERE path = 'big/d0/f50.c'",
                    "SELECT * FROM v_elements WHERE path = 'big/d0/f50.c'")) {
                String plan = plan(s, q);
                assertFalse(plan.matches("(?s).*\\bSCAN (n|nodes|e|elements)\\b(?! USING).*"), q + "\n" + plan);
                assertTrue(plan.contains("sqlite_autoindex_nodes_1"), q + "\n" + plan);
            }
            // Source filter: no scan of the big tables except via an index (project_id).
            for (String q : List.of(
                    "SELECT * FROM v_files WHERE source = 'big'",
                    "SELECT * FROM v_elements WHERE source = 'big'")) {
                String plan = plan(s, q);
                assertTrue(plan.contains("idx_nodes_project"), q + "\n" + plan);
                assertFalse(plan.matches("(?s).*\\bSCAN (e|elements)\\b(?! USING).*"), q + "\n" + plan);
            }
        }
    }

    private static String plan(Statement s, String q) throws SQLException {
        StringBuilder sb = new StringBuilder();
        try (ResultSet rs = s.executeQuery("EXPLAIN QUERY PLAN " + q)) {
            while (rs.next()) sb.append(rs.getString("detail")).append('\n');
        }
        return sb.toString();
    }
}
