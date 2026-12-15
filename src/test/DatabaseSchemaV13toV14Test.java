// @file_purpose Tests for v13→v14 schema migration: auto_refresh table rebuild with nullable interval_s, cron and next_run_at (ticket 2272).
// @keywords DatabaseSchema migration v13 v14 auto_refresh cron next_run_at table rebuild backfill cascade idempotent user_version
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV13toV14Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static final String V13_TABLE = "CREATE TABLE auto_refresh ("
        + " id INTEGER PRIMARY KEY,"
        + " source_id INTEGER NOT NULL REFERENCES projects(id) ON DELETE CASCADE,"
        + " folder TEXT, interval_s INTEGER NOT NULL, enabled INTEGER NOT NULL DEFAULT 1,"
        + " last_run_at INTEGER, last_status TEXT, progress TEXT, progress_at INTEGER,"
        + " update_type TEXT, last_revision TEXT)";

    /** Builds a v13 DB: fresh schema, then swaps auto_refresh back to its v13 shape with three interval rows. */
    private Path buildV13(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("DROP TABLE auto_refresh");
            s.execute(V13_TABLE);
            s.execute("CREATE INDEX idx_auto_refresh_source ON auto_refresh(source_id)");
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
            s.execute("INSERT INTO auto_refresh (id, source_id, folder, interval_s, enabled, last_run_at, last_status,"
                + " update_type, last_revision) VALUES (7, 1, 'src', 3600, 1, 10000, 'ok', 'git', 'abc123')");
            s.execute("INSERT INTO auto_refresh (id, source_id, interval_s, enabled) VALUES (9, 1, 60, 0)");
            s.execute("INSERT INTO auto_refresh (id, source_id, interval_s, last_run_at, last_status, progress, progress_at)"
                + " VALUES (12, 1, 120, 500, 'error: x', 'queued', 501)");
            s.execute("PRAGMA user_version = 13");
        }
        assertFalse(hasColumn(db, "cron"));
        return db;
    }

    private static boolean hasColumn(Path db, String column) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(auto_refresh)")) {
            while (rs.next()) if (column.equals(rs.getString("name"))) return true;
            return false;
        }
    }

    private static int userVersion(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.getInt(1);
        }
    }

    /** Column name/type/notnull triples of auto_refresh in table order. */
    private static List<String> shape(Path db) throws Exception {
        List<String> out = new ArrayList<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(auto_refresh)")) {
            while (rs.next()) {
                out.add(rs.getString("name") + ":" + rs.getString("type") + ":" + rs.getInt("notnull")
                    + ":" + rs.getString("dflt_value"));
            }
        }
        return out;
    }

    @Test
    void migration_v13ToV14_keepsRowsAndBackfillsNextRunAt() throws Exception {
        Path db = buildV13("v13.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());

        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
        AutoRefresh ar = new AutoRefresh(Database.getConnection());
        AutoRefresh.Entry git = ar.findById(7);
        assertEquals(1, git.sourceId());
        assertEquals("src", git.folder());
        assertEquals(3600, git.intervalS());
        assertNull(git.cron());
        assertTrue(git.enabled());
        assertEquals(10000L, git.lastRunAt());
        assertEquals("ok", git.lastStatus());
        assertEquals("git", git.updateType());
        assertEquals("abc123", git.lastRevision());
        assertEquals(13600L, git.nextRunAt());

        AutoRefresh.Entry never = ar.findById(9);
        assertNull(never.lastRunAt());
        assertFalse(never.enabled());
        assertEquals(60L, never.nextRunAt(), "NULL last_run_at counts as 0");
        assertTrue(AutoRefreshScheduler.isDue(never, 1000L), "never-run row stays due");
        assertFalse(AutoRefreshScheduler.isDue(git, 13599L));
        assertTrue(AutoRefreshScheduler.isDue(git, 13600L));

        AutoRefresh.Entry err = ar.findById(12);
        assertEquals("error: x", err.lastStatus());
        assertEquals("queued", err.progress());
        assertEquals(501L, err.progressAt());
        assertEquals(620L, err.nextRunAt());
        assertEquals(3, ar.list().size());
    }

    @Test
    void migration_v13ToV14_cascadeOnSourceDeleteStillWorks() throws Exception {
        Path db = buildV13("v13_cascade.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        try (Statement s = Database.getConnection().createStatement()) {
            s.execute("DELETE FROM projects WHERE id = 1");
        }
        assertTrue(new AutoRefresh(Database.getConnection()).list().isEmpty());
    }

    @Test
    void migration_v13ToV14_idempotent_columnAlreadyPresent() throws Exception {
        Path db = buildV13("v13_twice.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        // Re-stamp as v13: the rebuild must be skipped, rows untouched.
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 13");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
        assertEquals(3, new AutoRefresh(Database.getConnection()).list().size());
        assertEquals(13600L, new AutoRefresh(Database.getConnection()).findById(7).nextRunAt());
    }

    @Test
    void migratedShape_matchesFreshSchema() throws Exception {
        Path migrated = buildV13("v13_shape.db");
        Database.initialize(new LynxIndexConfiguration(), migrated.toString());
        Database.close();
        Path fresh = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), fresh.toString());
        Database.close();
        assertEquals(shape(fresh), shape(migrated));
        assertTrue(hasColumn(fresh, "cron"));
        assertTrue(hasColumn(fresh, "next_run_at"));
    }

    @Test
    void checkConstraint_rejectsBothOrNeither() throws Exception {
        Path db = tempDir.resolve("check.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        try (Statement s = Database.getConnection().createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
            assertThrows(java.sql.SQLException.class, () -> s.execute(
                "INSERT INTO auto_refresh (source_id, interval_s, cron, next_run_at) VALUES (1, 60, '@daily', 0)"));
            assertThrows(java.sql.SQLException.class, () -> s.execute(
                "INSERT INTO auto_refresh (source_id, next_run_at) VALUES (1, 0)"));
        }
    }
}
