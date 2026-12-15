// @file_purpose Tests for the v21 to v22 migration: relations table and its three indexes dropped, other tables intact, WARNING with row count and kinds, idempotent, fresh schema equals migrated schema (ticket 2920).
// @keywords DatabaseSchemaV21toV22Test relations drop table idx_relations migration v22 warning row count idempotent user_version fresh schema converge
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV21toV22Test {

    private static final String MIGRATION_LOGGER = "lynxindex.migrations.MigrationV21toV22";

    @TempDir
    Path tempDir;

    private final List<LogRecord> records = new ArrayList<>();
    private Handler handler;

    @BeforeEach
    void captureLog() {
        handler = new Handler() {
            @Override public void publish(LogRecord r) { records.add(r); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        Logger.getLogger(MIGRATION_LOGGER).addHandler(handler);
    }

    @AfterEach
    void tearDown() {
        Logger.getLogger(MIGRATION_LOGGER).removeHandler(handler);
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

    /** A v21 database: the relations table and its three indexes exist, optionally with rows. */
    private Path buildV21(String name, boolean withRows) throws Exception {
        Path db = fresh(name);
        try (Connection c = open(db); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE relations (id INTEGER PRIMARY KEY, project_id INTEGER NOT NULL REFERENCES projects(id), "
                + "src_path TEXT NOT NULL, dst_path TEXT NOT NULL, kind TEXT NOT NULL, origin TEXT NOT NULL, created_at INTEGER NOT NULL)");
            s.execute("CREATE INDEX idx_relations_src ON relations(src_path)");
            s.execute("CREATE INDEX idx_relations_dst ON relations(dst_path)");
            s.execute("CREATE UNIQUE INDEX idx_relations_unique ON relations(project_id, src_path, dst_path, kind)");
            if (withRows) {
                s.execute("INSERT INTO projects (id, name, path) VALUES (1, 'p', '/p')");
                s.execute("INSERT INTO relations (project_id, src_path, dst_path, kind, origin, created_at) VALUES "
                    + "(1, 'p/a.c', 'p/b.c', 'includes', 'manual', 1), (1, 'p/b.c', 'p/c.c', 'includes', 'manual', 2), "
                    + "(1, 'p/a.c', 'p/c.c', 'links-to', 'manual', 3)");
            }
            s.execute("PRAGMA user_version = 21");
        }
        return db;
    }

    private void migrate(Path db) throws Exception {
        Database.initialize(new LynxIndexConfiguration(), db.toString());
        Database.close();
    }

    private static long scalar(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private static List<String> objectNames(Connection c) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT type || ' ' || name FROM sqlite_master WHERE name NOT LIKE 'nodes_fts%' ORDER BY 1")) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    private List<LogRecord> warnings() {
        return records.stream().filter(r -> r.getLevel() == Level.WARNING).toList();
    }

    @Test
    void freshDatabaseHasNoRelationsTable() throws Exception {
        try (Connection c = open(fresh("fresh.db"))) {
            assertEquals(23, DatabaseSchema.SCHEMA_VERSION);
            assertEquals(23, scalar(c, "PRAGMA user_version"));
            assertEquals(0, scalar(c, "SELECT count(*) FROM sqlite_master WHERE name LIKE '%relations%'"));
        }
    }

    @Test
    void migrationDropsTableAndIndexesAndKeepsTheRest() throws Exception {
        Path db = buildV21("v21.db", false);
        try (Connection c = open(db)) {
            assertEquals(4, scalar(c, "SELECT count(*) FROM sqlite_master WHERE name LIKE '%relations%'"));
        }
        migrate(db);
        try (Connection c = open(db)) {
            assertEquals(23, scalar(c, "PRAGMA user_version"));
            assertEquals(0, scalar(c, "SELECT count(*) FROM sqlite_master WHERE name LIKE '%relations%'"));
            for (String t : new String[] {"projects", "nodes", "chunks", "elements", "parsers", "parsed_files", "node_types",
                    "index_states", "auto_refresh", "source_config", "reports", "nodes_fts"}) {
                assertEquals(1, scalar(c, "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = '" + t + "'"), t);
            }
            assertTrue(scalar(c, "SELECT count(*) FROM node_types") > 0);
        }
        assertTrue(warnings().isEmpty(), "no rows, no warning: " + warnings());
    }

    @Test
    void migratedSchemaEqualsFreshSchema() throws Exception {
        Path migrated = buildV21("v21_conv.db", true);
        migrate(migrated);
        try (Connection m = open(migrated); Connection f = open(fresh("fresh_conv.db"))) {
            assertEquals(objectNames(f), objectNames(m));
        }
    }

    @Test
    void rowsAreDroppedWithAWarningNamingCountAndKinds() throws Exception {
        Path db = buildV21("v21_rows.db", true);
        migrate(db);
        try (Connection c = open(db)) {
            assertEquals(0, scalar(c, "SELECT count(*) FROM sqlite_master WHERE name LIKE '%relations%'"));
            assertEquals(1, scalar(c, "SELECT count(*) FROM projects"), "other data intact");
        }
        List<LogRecord> w = warnings();
        assertEquals(1, w.size(), w.toString());
        String msg = w.get(0).getMessage();
        assertTrue(msg.contains("3 row(s)"), msg);
        assertTrue(msg.contains("includes=2") && msg.contains("links-to=1"), msg);
    }

    @Test
    void migrationIsIdempotent() throws Exception {
        Path db = buildV21("v21_twice.db", true);
        migrate(db);
        List<String> before;
        try (Connection c = open(db)) {
            before = objectNames(c);
            try (Statement s = c.createStatement()) { s.execute("PRAGMA user_version = 21"); }
        }
        records.clear();
        migrate(db);
        try (Connection c = open(db)) {
            assertEquals(23, scalar(c, "PRAGMA user_version"));
            assertEquals(before, objectNames(c));
        }
        assertTrue(warnings().isEmpty(), "second run has nothing to drop: " + warnings());
    }
}
