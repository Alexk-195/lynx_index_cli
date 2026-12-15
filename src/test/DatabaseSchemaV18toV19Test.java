// @file_purpose Tests for the v18 to v19 migration: table reports exists fresh and after migration with identical definition, idempotent, keeps data (ticket 2820).
// @keywords DatabaseSchemaV18toV19Test reports table migration v19 user_version idempotent unique name sqlite_master
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV18toV19Test {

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

    private static String tableSql(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'reports'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private Path buildV18(String name) throws Exception {
        Path db = fresh(name);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("DROP TABLE reports");
            s.execute("PRAGMA user_version = 18");
        }
        return db;
    }

    @Test
    void migratedDbHasSameReportsTableAsFresh() throws Exception {
        Path migrated = buildV18("v18.db");
        Database.initialize(new LynxIndexConfiguration(), migrated.toString());
        Database.close();
        try (Connection m = open(migrated); Connection f = open(fresh("fresh.db"));
             Statement s = m.createStatement(); ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            assertEquals(23, rs.getInt(1));
            assertNotNull(tableSql(f));
            // normalise whitespace and comments: the migration DDL carries none
            assertEquals(strip(tableSql(f)), strip(tableSql(m)));
        }
    }

    private static String strip(String ddl) {
        return ddl.replaceAll("--[^\\n]*", "").replaceAll("\\s+", " ").replace("( ", "(").replace(" )", ")").trim();
    }

    @Test
    void migrationIsIdempotentAndKeepsRows() throws Exception {
        Path db = buildV18("v18_twice.db");
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        try (Statement s = Database.getConnection().createStatement()) {
            s.execute("INSERT INTO reports (name, description, sql, created) VALUES ('a', 'b', 'SELECT 1', 5)");
        }
        Database.close();
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("PRAGMA user_version = 18");
        }
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        try (Statement s = Database.getConnection().createStatement(); ResultSet rs = s.executeQuery("SELECT count(*) FROM reports")) {
            assertEquals(1, rs.getInt(1));
        }
    }

    @Test
    void nameIsUnique() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("u.db").toString());
        try (Statement s = Database.getConnection().createStatement()) {
            s.execute("INSERT INTO reports (name, description, sql, created) VALUES ('a', 'b', 'SELECT 1', 5)");
            assertThrows(SQLException.class, () ->
                s.execute("INSERT INTO reports (name, description, sql, created) VALUES ('a', 'c', 'SELECT 2', 6)"));
        }
    }
}
