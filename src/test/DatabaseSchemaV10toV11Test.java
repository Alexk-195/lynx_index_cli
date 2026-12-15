// @file_purpose Tests for v10→v11 schema migration: nullable auto_refresh.update_type column (ticket 1740).
// @keywords DatabaseSchema migration v10 v11 auto_refresh update_type idempotent columnExists user_version
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV10toV11Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static boolean hasUpdateType(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(auto_refresh)")) {
            while (rs.next()) if ("update_type".equals(rs.getString("name"))) return true;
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

    /** Builds a v10 DB: fresh schema, then drops the new column and stamps user_version 10. */
    private Path buildV10(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("ALTER TABLE auto_refresh DROP COLUMN update_type");
            s.execute("PRAGMA user_version = 10");
        }
        assertFalse(hasUpdateType(db));
        return db;
    }

    @Test
    void migration_v10ToV11_addsUpdateTypeColumn_keepingRows() throws Exception {
        Path db = buildV10("v10.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
            s.execute("INSERT INTO auto_refresh (source_id, interval_s) VALUES (1, 60)");
        }

        Database.initialize(new LynxIndexConfiguration(), db.toString());

        assertTrue(hasUpdateType(db));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
        AutoRefresh.Entry e = new AutoRefresh(Database.getConnection()).list().get(0);
        assertNull(e.updateType(), "Existing rows keep NULL update_type (no pre-action)");
        assertEquals(60, e.intervalS());
    }

    @Test
    void migration_v10ToV11_idempotent_columnAlreadyPresent() throws Exception {
        Path db = buildV10("v10_has_column.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("ALTER TABLE auto_refresh ADD COLUMN update_type TEXT");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }

    @Test
    void freshDb_hasUpdateTypeColumn() throws Exception {
        Path db = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        assertTrue(hasUpdateType(db));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }
}
