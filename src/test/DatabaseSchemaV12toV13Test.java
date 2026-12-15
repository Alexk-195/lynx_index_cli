// @file_purpose Tests for v12→v13 schema migration: nullable projects.description column (ticket 1920).
// @keywords DatabaseSchema migration v12 v13 projects description idempotent columnExists user_version
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV12toV13Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static boolean hasDescription(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(projects)")) {
            while (rs.next()) if ("description".equals(rs.getString("name"))) return true;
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

    /** Builds a v12 DB: fresh schema, then drops the new column and stamps user_version 12. */
    private Path buildV12(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("ALTER TABLE projects DROP COLUMN description");
            s.execute("PRAGMA user_version = 12");
        }
        assertFalse(hasDescription(db));
        return db;
    }

    @Test
    void migration_v12ToV13_addsDescriptionColumn_keepingRows() throws Exception {
        Path db = buildV12("v12.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
        }

        Database.initialize(new LynxIndexConfiguration(), db.toString());

        assertTrue(hasDescription(db));
        assertEquals(23, DatabaseSchema.SCHEMA_VERSION);
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
        Projects projects = new Projects(Database.getConnection());
        assertNotNull(projects.findByName("p"), "Existing rows survive");
        assertNull(projects.findDescription("p"), "Existing rows get NULL description");
    }

    @Test
    void migration_v12ToV13_idempotent_columnAlreadyPresent() throws Exception {
        Path db = buildV12("v12_has_column.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement()) {
            s.execute("ALTER TABLE projects ADD COLUMN description TEXT");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }

    @Test
    void freshDb_hasDescriptionColumn() throws Exception {
        Path db = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        assertTrue(hasDescription(db));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, userVersion(db));
    }
}
