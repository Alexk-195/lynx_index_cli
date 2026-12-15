// @file_purpose Tests for v11→v12 schema migration: nullable auto_refresh.last_revision column (ticket 1750).
// @keywords DatabaseSchema migration v11 v12 auto_refresh last_revision idempotent columnExists user_version
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV11toV12Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static boolean hasLastRevision(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(auto_refresh)")) {
            while (rs.next()) if ("last_revision".equals(rs.getString("name"))) return true;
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

    /** Builds a v11 DB: fresh schema, then drops the new column and stamps user_version 11. */
    private Path buildV11(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("ALTER TABLE auto_refresh DROP COLUMN last_revision");
            s.execute("PRAGMA user_version = 11");
        }
        assertFalse(hasLastRevision(db));
        return db;
    }

    @Test
    void migration_v11ToV12_addsLastRevisionColumn_keepingRows() throws Exception {
        Path db = buildV11("v11.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
            s.execute("INSERT INTO auto_refresh (source_id, interval_s) VALUES (1, 60)");
        }

        Database.initialize(new LynxIndexConfiguration(), db.toString());

        assertTrue(hasLastRevision(db));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
        AutoRefresh.Entry e = new AutoRefresh(Database.getConnection()).list().get(0);
        assertNull(e.lastRevision(), "Existing rows keep NULL last_revision (no pre-action)");
        assertEquals(60, e.intervalS());
    }

    @Test
    void migration_v11ToV12_idempotent_columnAlreadyPresent() throws Exception {
        Path db = buildV11("v11_has_column.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("ALTER TABLE auto_refresh ADD COLUMN last_revision TEXT");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }

    @Test
    void freshDb_hasLastRevisionColumn() throws Exception {
        Path db = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        assertTrue(hasLastRevision(db));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }
}
