// @file_purpose Tests for the v19 to v20 migration: generated column elements.simple_name and index idx_elements_simple, same as fresh, idempotent, keeps and computes rows (ticket 2860).
// @keywords DatabaseSchemaV19toV20Test elements simple_name generated column idx_elements_simple migration v20 user_version idempotent table_xinfo
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV19toV20Test {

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

    private static Connection open(Path db) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + db);
    }

    /** A v19 database: the v20 table rebuilt without simple_name (DROP COLUMN cannot drop an indexed column). */
    private Path buildV19(String name) throws Exception {
        Path db = fresh(name);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("DROP INDEX idx_elements_simple");
            s.execute("ALTER TABLE elements DROP COLUMN simple_name");
            s.execute("INSERT INTO projects (id, name, path) VALUES (1, 'p', '/p')");
            s.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (10, 1, 1, 2, 'p/a.cc')");
            s.execute("INSERT INTO elements (id, file_id, kind, qualified_name, start_line, end_line) VALUES"
                + " (1, 10, 'cls', 'gui::Widget_Clock', 1, 9),"
                + " (2, 10, 'mth', 'gui::Widget_Clock::startRun(int)', 2, 3),"
                + " (3, 10, 'fn', 'TEST(Widget_Clock, StartRun)', 4, 5),"
                + " (4, 10, 'mth', 'ns::Matcher::operator()(int)', 6, 7)");
            s.execute("PRAGMA user_version = 19");
        }
        return db;
    }

    private static List<String> columns(Connection c) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA table_xinfo(elements)")) {
            while (rs.next()) out.add(rs.getString("name") + " " + rs.getString("type") + " hidden=" + rs.getInt("hidden"));
        }
        return out;
    }

    private static String indexSql(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'idx_elements_simple'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static String strip(String ddl) {
        return ddl.replaceAll("--[^\\n]*", "").replaceAll("\\s+", " ").replace("( ", "(").replace(" )", ")").trim();
    }

    /** The column definition text as stored in sqlite_master (fresh: inside CREATE TABLE; migrated: appended). */
    private static String columnDef(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'elements'")) {
            String sql = strip(rs.getString(1));
            int i = sql.indexOf("simple_name TEXT GENERATED");
            assertTrue(i >= 0, sql);
            return sql.substring(i, sql.indexOf(" VIRTUAL", i) + " VIRTUAL".length());
        }
    }

    @Test
    void migratedDbHasSameColumnAndIndexAsFresh() throws Exception {
        Path migrated = buildV19("v19.db");
        Database.initialize(new LynxIndexConfiguration(), migrated.toString());
        Database.close();
        try (Connection m = open(migrated); Connection f = open(fresh("fresh.db"));
             Statement s = m.createStatement(); ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            assertEquals(23, rs.getInt(1));
            assertEquals(columns(f), columns(m));
            assertTrue(columns(f).contains("simple_name TEXT hidden=2"), columns(f).toString());   // 2 = VIRTUAL generated
            assertNotNull(indexSql(f));
            assertEquals(indexSql(f), indexSql(m));
            assertEquals(columnDef(f), columnDef(m), "schema.sql and MigrationV19toV20 use the same expression");
        }
    }

    @Test
    void migrationComputesExistingRowsAndIsIdempotent() throws Exception {
        Path db = buildV19("v19_twice.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 19");
        }
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = open(db); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT id, simple_name FROM elements ORDER BY id")) {
            String[] want = {"Widget_Clock", "startRun", "TEST", "operator()"};
            for (String w : want) {
                assertTrue(rs.next());
                assertEquals(w, rs.getString(2));
            }
            assertFalse(rs.next());
        }
        try (Connection c = open(db); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("EXPLAIN QUERY PLAN SELECT id FROM elements WHERE simple_name = 'startRun'")) {
            assertTrue(rs.next());
            assertTrue(rs.getString(4).contains("idx_elements_simple"), rs.getString(4));
        }
    }
}
