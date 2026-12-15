// @file_purpose Tests for v15 to v16 schema migration: source_config table, primary key, cascade, migrated schema equals fresh schema (ticket 2381).
// @keywords DatabaseSchemaV15toV16Test source_config project_id key value primary key cascade migration v16
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV15toV16Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private Path buildV15(String name) throws Exception {
        Path db = tempDir.resolve(name);
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement s = c.createStatement()) {
            s.execute("DROP TABLE source_config");
            s.execute("PRAGMA user_version = 15");
        }
        return db;
    }

    private static String shape(Path db) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("PRAGMA table_info(source_config)")) {
                while (rs.next()) sb.append(rs.getString("name")).append(':').append(rs.getString("type"))
                    .append(':').append(rs.getInt("notnull")).append(':').append(rs.getInt("pk")).append(';');
            }
            try (ResultSet rs = s.executeQuery("PRAGMA foreign_key_list(source_config)")) {
                while (rs.next()) sb.append("fk ").append(rs.getString("from")).append("->").append(rs.getString("table"))
                    .append('.').append(rs.getString("to")).append(' ').append(rs.getString("on_delete")).append(';');
            }
        }
        return sb.toString();
    }

    private static int userVersion(Path db) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement s = c.createStatement(); ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.getInt(1);
        }
    }

    @Test
    void schemaVersion_is19() {
        assertEquals(23, DatabaseSchema.SCHEMA_VERSION);
    }

    @Test
    void migration_createsTable_keepsRows() throws Exception {
        Path db = buildV15("v15.db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement s = c.createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
        }
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        assertEquals(23, userVersion(db));
        assertFalse(shape(db).isEmpty());
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT count(*) FROM projects")) {
            assertEquals(1, rs.getInt(1));
        }
    }

    @Test
    void migratedSchema_matchesFreshSchema() throws Exception {
        Path migrated = buildV15("v15_shape.db");
        Database.initialize(new LynxIndexConfiguration(), migrated.toString());
        Database.close();
        Path fresh = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), fresh.toString());
        Database.close();
        assertFalse(shape(fresh).isEmpty());
        assertEquals(shape(fresh), shape(migrated));
    }

    @Test
    void migration_idempotent() throws Exception {
        Path db = buildV15("v15_twice.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 15");
        }
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), db.toString()));
        assertEquals(23, userVersion(db));
    }

    @Test
    void primaryKey_rejectsDuplicate_andDeletingProjectCascades() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("t.db").toString());
        try (Statement s = Database.getConnection().createStatement()) {
            s.execute("INSERT INTO projects (name, path) VALUES ('p', '/tmp/p')");
            s.execute("INSERT INTO source_config (project_id, key, value) VALUES (1, 'h_language', 'c')");
            assertThrows(SQLException.class,
                () -> s.execute("INSERT INTO source_config (project_id, key, value) VALUES (1, 'h_language', 'cpp')"));
            assertThrows(SQLException.class,
                () -> s.execute("INSERT INTO source_config (project_id, key, value) VALUES (99, 'k', 'v')"));
            s.execute("DELETE FROM projects WHERE id = 1");
            try (ResultSet rs = s.executeQuery("SELECT count(*) FROM source_config")) {
                assertEquals(0, rs.getInt(1));
            }
        }
    }
}
