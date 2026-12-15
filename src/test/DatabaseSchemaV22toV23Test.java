// @file_purpose Tests for the v22 to v23 migration (ticket 3023): grep_index_pending table, its index and three triggers are created, same stored SQL as a fresh database, idempotent, existing rows kept.
// @keywords DatabaseSchemaV22toV23Test grep_index_pending grep_pending_ins grep_pending_upd grep_pending_del migration v23 idempotent user_version fresh schema converge sqlite_master triggers
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV22toV23Test {

    private static final List<String> OBJECTS = List.of(
        "grep_index_pending", "idx_grep_pending_project", "grep_pending_ins", "grep_pending_upd", "grep_pending_del");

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

    private static Map<String, String> sqlOf(Connection c) throws SQLException {
        Map<String, String> m = new LinkedHashMap<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT name, sql FROM sqlite_master ORDER BY name")) {
            while (rs.next()) m.put(rs.getString(1), rs.getString(2));
        }
        return m;
    }

    private static int scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { return rs.getInt(1); }
    }

    /** A v22 database: a fresh one without the v23 objects, with a file node already in it. */
    private Path buildV22(String name) throws Exception {
        Path db = fresh(name);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            for (String t : List.of("grep_pending_ins", "grep_pending_upd", "grep_pending_del")) s.execute("DROP TRIGGER " + t);
            s.execute("DROP INDEX idx_grep_pending_project");
            s.execute("DROP TABLE grep_index_pending");
            s.execute("INSERT INTO projects (id, name, path) VALUES (1, 'p', '/p')");
            s.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (1, 1, 1, 2, 'p/a.c')");
            s.execute("PRAGMA user_version = 22");
        }
        return db;
    }

    private void migrate(Path db) throws Exception {
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
    }

    @Test
    void freshDatabaseHasTheObjects() throws Exception {
        try (Connection c = open(fresh("fresh.db"))) {
            assertEquals(23, DatabaseSchema.SCHEMA_VERSION);
            assertEquals(23, scalar(c, "PRAGMA user_version"));
            Map<String, String> m = sqlOf(c);
            for (String o : OBJECTS) assertNotNull(m.get(o), o);
        }
    }

    @Test
    void migrationCreatesTheSameObjectsAsAFreshDatabase() throws Exception {
        Path db = buildV22("v22.db");
        try (Connection c = open(db)) {
            assertEquals(0, scalar(c, "SELECT count(*) FROM sqlite_master WHERE name LIKE '%grep%'"));
        }
        migrate(db);
        try (Connection m = open(db); Connection f = open(fresh("fresh.db"))) {
            assertEquals(23, scalar(m, "PRAGMA user_version"));
            Map<String, String> ms = sqlOf(m), fs = sqlOf(f);
            for (String o : OBJECTS) assertEquals(fs.get(o), ms.get(o), o);
            assertEquals(fs.keySet(), ms.keySet(), "same set of schema objects");
            assertEquals(1, scalar(m, "SELECT count(*) FROM nodes"), "existing rows are kept");
            assertEquals(0, scalar(m, "SELECT count(*) FROM grep_index_pending"), "a source without index starts with no pending rows");
        }
    }

    @Test
    void migrationIsIdempotent() throws Exception {
        Path db = buildV22("twice.db");
        migrate(db);
        try (Connection c = open(db); Statement s = c.createStatement()) { s.execute("PRAGMA user_version = 22"); }
        assertDoesNotThrow(() -> migrate(db));
        // and when only some objects exist (an interrupted earlier attempt)
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("DROP TRIGGER grep_pending_upd");
            s.execute("PRAGMA user_version = 22");
        }
        migrate(db);
        try (Connection c = open(db)) {
            for (String o : OBJECTS) assertNotNull(sqlOf(c).get(o), o);
            assertEquals(23, scalar(c, "PRAGMA user_version"));
        }
    }

    @Test
    void migratedTriggersWork() throws Exception {
        Path db = buildV22("trig.db");
        migrate(db);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (2, 1, 1, 2, 'p/b.c')");
            s.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (3, 1, 2, 2, 'p/dir')");
            assertEquals(1, scalar(c, "SELECT count(*) FROM grep_index_pending"));
            s.execute("UPDATE nodes SET mtime = 5 WHERE id = 2");
            assertEquals(1, scalar(c, "SELECT count(*) FROM grep_index_pending"));
            s.execute("DELETE FROM nodes WHERE id = 1");
            assertEquals(2, scalar(c, "SELECT count(*) FROM grep_index_pending"));
        }
    }
}
