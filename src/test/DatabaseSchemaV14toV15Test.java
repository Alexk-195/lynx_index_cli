// @file_purpose Tests for v14 to v15 schema migration: parsers, parsed_files and elements tables, cascades, uniqueness, and the read-only SQL connection checks (ticket 2370).
// @keywords DatabaseSchemaV14toV15Test parsers parsed_files elements query_only ATTACH load_extension SQLITE_LIMIT_ATTACHED read-only cascade
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV14toV15Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static final String[] NEW_TABLES = {"parsers", "parsed_files", "elements"};
    private static final String[] NEW_INDEXES = {"idx_elements_parent", "idx_elements_qname", "idx_elements_kind"};

    /** Builds a v14 DB: fresh schema with the three v15 tables dropped again and user_version 14. */
    private Path buildV14(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("DROP TABLE elements");
            s.execute("DROP TABLE parsed_files");
            s.execute("DROP TABLE parsers");
            s.execute("PRAGMA user_version = 14");
        }
        return db;
    }

    private static int userVersion(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.getInt(1);
        }
    }

    /** Structural shape (columns, foreign keys, indexes with columns) of the new tables; comment/whitespace independent. */
    private static List<String> ddl(Path db) throws Exception {
        List<String> out = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            for (String t : NEW_TABLES) {
                try (ResultSet rs = s.executeQuery("PRAGMA table_info(" + t + ")")) {
                    while (rs.next()) out.add(t + " col " + rs.getString("name") + ":" + rs.getString("type")
                        + ":" + rs.getInt("notnull") + ":" + rs.getInt("pk"));
                }
                try (ResultSet rs = s.executeQuery("PRAGMA foreign_key_list(" + t + ")")) {
                    while (rs.next()) out.add(t + " fk " + rs.getString("from") + "->" + rs.getString("table")
                        + "." + rs.getString("to") + " " + rs.getString("on_delete"));
                }
                List<String> idx = new ArrayList<>();
                try (ResultSet rs = s.executeQuery("PRAGMA index_list(" + t + ")")) {
                    while (rs.next()) idx.add(rs.getString("name") + ":" + rs.getInt("unique") + ":" + rs.getString("origin"));
                }
                for (String i : idx) {
                    String name = i.substring(0, i.indexOf(':'));
                    StringBuilder cols = new StringBuilder();
                    try (ResultSet rs = s.executeQuery("PRAGMA index_info(" + name + ")")) {
                        while (rs.next()) cols.append(rs.getString("name")).append(',');
                    }
                    // auto-index names embed a sequence number; compare by columns for those
                    out.add(t + " idx " + (i.endsWith(":c") || i.endsWith(":pk") ? i : i.replaceFirst("^[^:]*", "auto"))
                        .replaceFirst("^sqlite_autoindex_[^:]*", "auto") + " " + cols);
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    private static boolean exists(Path db, String name) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT 1 FROM sqlite_master WHERE name = '" + name + "'")) {
            return rs.next();
        }
    }

    /** Fresh DB with project p, file node (id returned), parser id 1. */
    private long freshWithFile() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("t.db").toString());
        Connection c = Database.getConnection();
        try (Statement s = c.createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
            s.execute("INSERT INTO nodes (project_id, type_id, state_id, path) "
                + "VALUES (1, 1, 1, 'p/A.java')");
            s.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            try (ResultSet rs = s.executeQuery("SELECT id FROM nodes WHERE path = 'p/A.java'")) {
                return rs.getLong(1);
            }
        }
    }

    private static void element(Statement s, long id, long fileId, String parent, String kind, String qn, int start)
            throws SQLException {
        s.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, start_line, end_line) VALUES ("
            + id + ", " + fileId + ", " + parent + ", '" + kind + "', '" + qn + "', " + start + ", " + (start + 5) + ")");
    }

    @Test
    void schemaVersion_isAtLeast15() {
        assertTrue(DatabaseSchema.SCHEMA_VERSION >= 15);
    }

    @Test
    void migration_v14ToV15_createsTablesAndIndexes() throws Exception {
        Path db = buildV14("v14.db");
        for (String t : NEW_TABLES) assertFalse(exists(db, t));
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
        for (String t : NEW_TABLES) assertTrue(exists(db, t), t);
        for (String i : NEW_INDEXES) assertTrue(exists(db, i), i);
    }

    @Test
    void migratedSchema_matchesFreshSchema() throws Exception {
        Path migrated = buildV14("v14_shape.db");
        Database.initialize(new LynxIndexConfiguration(), migrated.toString());
        Database.close();
        Path fresh = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), fresh.toString());
        Database.close();
        assertFalse(ddl(fresh).isEmpty());
        assertEquals(ddl(fresh), ddl(migrated));
    }

    @Test
    void migration_v14ToV15_idempotent() throws Exception {
        Path db = buildV14("v14_twice.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 14");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }

    @Test
    void deletingNode_cascadesToParsedFilesAndElements() throws Exception {
        long f = freshWithFile();
        try (Statement s = Database.getConnection().createStatement()) {
            s.execute("INSERT INTO parsed_files (file_id, parser_id) VALUES (" + f + ", 1)");
            element(s, 1, f, "NULL", "cls", "A", 1);
            s.execute("DELETE FROM nodes WHERE id = " + f);
            for (String t : new String[] {"parsed_files", "elements"}) {
                try (ResultSet rs = s.executeQuery("SELECT count(*) FROM " + t)) {
                    assertEquals(0, rs.getInt(1), t);
                }
            }
        }
    }

    @Test
    void deletingElement_cascadesToChildren() throws Exception {
        long f = freshWithFile();
        try (Statement s = Database.getConnection().createStatement()) {
            element(s, 1, f, "NULL", "cls", "A", 1);
            element(s, 2, f, "1", "mth", "A.m()", 2);
            element(s, 3, f, "2", "fld", "A.m().x", 3);
            s.execute("DELETE FROM elements WHERE id = 1");
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM elements")) {
                assertEquals(0, rs.getInt(1));
            }
        }
    }

    @Test
    void duplicateElementKey_fails_butDifferentStartLineOk() throws Exception {
        long f = freshWithFile();
        try (Statement s = Database.getConnection().createStatement()) {
            element(s, 1, f, "NULL", "mth", "A.m()", 2);
            assertThrows(SQLException.class, () -> element(s, 2, f, "NULL", "mth", "A.m()", 2));
            assertDoesNotThrow(() -> element(s, 3, f, "NULL", "mth", "A.m()", 20));
            assertDoesNotThrow(() -> element(s, 4, f, "NULL", "fn", "A.m()", 2));
        }
    }

    @Test
    void parserName_isUnique() throws Exception {
        freshWithFile();
        try (Statement s = Database.getConnection().createStatement()) {
            assertThrows(SQLException.class, () -> s.execute("INSERT INTO parsers (name) VALUES ('java@1')"));
        }
    }

    @Test
    void parsedFile_requiresExistingParser_andNullableError() throws Exception {
        long f = freshWithFile();
        try (Statement s = Database.getConnection().createStatement()) {
            assertThrows(SQLException.class,
                () -> s.execute("INSERT INTO parsed_files (file_id, parser_id) VALUES (" + f + ", 99)"));
            s.execute("INSERT INTO parsed_files (file_id, parser_id, error) VALUES (" + f + ", 1, 'boom')");
            try (ResultSet rs = s.executeQuery("SELECT error FROM parsed_files")) {
                assertEquals("boom", rs.getString(1));
            }
        }
    }

    // ---- Read-only connection checks for the future MCP SQL tool ----

    private Connection readOnlyConn() throws Exception {
        freshWithFile();
        Database.close();
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + tempDir.resolve("t.db"));
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA query_only = ON");
        }
        return c;
    }

    @Test
    void queryOnly_allowsSelect_rejectsWrites() throws Exception {
        try (Connection c = readOnlyConn(); Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM elements")) {
                assertEquals(0, rs.getInt(1));
            }
            assertThrows(SQLException.class, () -> s.execute("INSERT INTO parsers (name) VALUES ('x@1')"));
            assertThrows(SQLException.class, () -> s.execute("UPDATE parsers SET name = 'y' WHERE id = 1"));
            assertThrows(SQLException.class, () -> s.execute("DELETE FROM parsers"));
            assertThrows(SQLException.class, () -> s.execute("CREATE TABLE zz (a INTEGER)"));
        }
    }

    /**
     * Findings for the MCP SQL tool (see the ticket result): on a plain {@code query_only} connection
     * load_extension is refused, but ATTACH DATABASE is NOT refused and {@code PRAGMA query_only = OFF}
     * re-enables writes. This test pins that observed behaviour so a driver change is noticed.
     */
    @Test
    void queryOnly_attachSucceeds_loadExtensionFails_pragmaCanReenableWrites() throws Exception {
        try (Connection c = readOnlyConn(); Statement s = c.createStatement()) {
            String other = tempDir.resolve("other.db").toString().replace("'", "''");
            assertTrue(outcome(s, "SELECT load_extension('/nonexistent/ext.so')").startsWith("FAIL"),
                "load_extension must fail");
            assertEquals("OK (executed)", outcome(s, "ATTACH DATABASE '" + other + "' AS o"),
                "ATTACH is not blocked by query_only");
            assertTrue(outcome(s, "CREATE TABLE o.z (a INTEGER)").startsWith("FAIL"),
                "writes into an attached db are still refused");
            assertEquals("OK (executed)", outcome(s, "PRAGMA query_only = OFF"));
            assertEquals("OK (executed)", outcome(s, "INSERT INTO parsers (name) VALUES ('z@1')"),
                "query_only can be switched off from SQL, so the tool must not rely on it alone");
        }
    }

    /**
     * Hardened read-only connection recommended for the MCP SQL tool: file opened read-only
     * (SQLITE_OPEN_READONLY, cannot be undone by PRAGMA), SQLITE_LIMIT_ATTACHED = 0, query_only ON.
     */
    @Test
    void hardenedReadOnlyConnection_rejectsWritesAttachPragmaAndExtensions() throws Exception {
        freshWithFile();
        Database.close();
        org.sqlite.SQLiteConfig cfg = new org.sqlite.SQLiteConfig();
        cfg.setReadOnly(true);
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + tempDir.resolve("t.db"), cfg.toProperties());
             Statement s = c.createStatement()) {
            c.unwrap(org.sqlite.SQLiteConnection.class).getDatabase()
                .limit(org.sqlite.SQLiteLimits.SQLITE_LIMIT_ATTACHED.getId(), 0);
            s.execute("PRAGMA query_only = ON");
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM nodes")) {
                assertEquals(1, rs.getInt(1));
            }
            String other = tempDir.resolve("other.db").toString().replace("'", "''");
            assertTrue(outcome(s, "ATTACH DATABASE '" + other + "' AS o").startsWith("FAIL"));
            assertTrue(outcome(s, "ATTACH DATABASE ':memory:' AS o").startsWith("FAIL"));
            assertFalse(java.nio.file.Files.exists(tempDir.resolve("other.db")), "ATTACH must not create a file");
            assertTrue(outcome(s, "SELECT load_extension('/nonexistent/ext.so')").startsWith("FAIL"));
            outcome(s, "PRAGMA query_only = OFF");
            assertTrue(outcome(s, "INSERT INTO parsers (name) VALUES ('z@1')").startsWith("FAIL"),
                "read-only open mode survives PRAGMA query_only = OFF");
            assertTrue(outcome(s, "CREATE TABLE zz (a INTEGER)").startsWith("FAIL"));
        }
    }

    private static String outcome(Statement s, String sql) {
        try {
            s.execute(sql);
            return "OK (executed)";
        } catch (SQLException e) {
            return "FAIL: " + e.getMessage();
        }
    }
}
