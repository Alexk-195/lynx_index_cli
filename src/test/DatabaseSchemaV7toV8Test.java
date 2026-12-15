// @file_purpose Tests for v7→v8 schema migration: auto_refresh table (background refresh schedule).
// @keywords DatabaseSchema migration v7 v8 auto_refresh PRAGMA user_version foreign_keys cascade
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV7toV8Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    // -------------------------------------------------------------------------
    // Migration: v7 DB gains auto_refresh table
    // -------------------------------------------------------------------------

    @Test
    void migration_v7ToV8_addsAutoRefreshTable() throws Exception {
        Path dbPath = tempDir.resolve("v7.db");
        buildV7Schema(dbPath);

        assertFalse(tableExists(dbPath, "auto_refresh"),
            "auto_refresh should not exist before migration");

        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        assertTrue(tableExists(dbPath, "auto_refresh"),
            "auto_refresh should exist after v7→v8 migration");
        assertEquals(DatabaseSchema.SCHEMA_VERSION, getUserVersion(dbPath), "user_version should be current after migration");
        assertFalse(tableExists(dbPath, "keyword_nodes"), "v9→v10 must drop keyword_nodes");
        assertFalse(tableExists(dbPath, "keywords_fts"), "v9→v10 must drop keywords_fts");
    }

    @Test
    void migration_v7ToV8_idempotent_tableAlreadyPresent() throws Exception {
        Path dbPath = tempDir.resolve("v7_already_migrated.db");
        buildV7Schema(dbPath);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement()) {
            s.execute("CREATE TABLE auto_refresh (id INTEGER PRIMARY KEY, source_id INTEGER NOT NULL "
                + "REFERENCES projects(id) ON DELETE CASCADE, folder TEXT, interval_s INTEGER NOT NULL, "
                + "enabled INTEGER NOT NULL DEFAULT 1, last_run_at INTEGER, last_status TEXT)");
        }

        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), dbPath.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, getUserVersion(dbPath));
    }

    // -------------------------------------------------------------------------
    // Fresh DB: auto_refresh table exists from schema.sql
    // -------------------------------------------------------------------------

    @Test
    void freshDb_hasAutoRefreshTable() throws Exception {
        Path dbPath = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        assertFalse(tableExists(dbPath, "keyword_nodes"), "Fresh DB must not create keyword_nodes");
        assertFalse(tableExists(dbPath, "keywords_fts"), "Fresh DB must not create keywords_fts");
        assertTrue(tableExists(dbPath, "auto_refresh"), "Fresh DB should have auto_refresh table");
        assertEquals(DatabaseSchema.SCHEMA_VERSION, getUserVersion(dbPath));
    }

    // -------------------------------------------------------------------------
    // Cascade: deleting a project removes its auto_refresh rows
    // -------------------------------------------------------------------------

    @Test
    void removeSource_withAutoRefreshRows_cascadesAndSucceeds() throws Exception {
        Path dbPath = tempDir.resolve("cascade.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);
        Nodes nodes = new Nodes(conn);
        AutoRefresh autoRefresh = new AutoRefresh(conn);

        Projects.Entry proj = Database.inTransaction(() ->
            projects.ensureWithRootNode("cascaderepo", tempDir.toString(), nodes));
        AutoRefresh.Entry row = Database.inTransaction(() -> autoRefresh.add(proj.id(), null, 120));
        assertEquals(1, autoRefresh.listBySource(proj.id()).size());

        // Mirror RemoveSourceCommand's FK-safe delete order (ends with projects.delete(projectId),
        // which is what would fail without ON DELETE CASCADE on auto_refresh.source_id).
        Database.inTransaction(() -> {
            projects.clearRootNode(proj.id());
            nodes.clearParentIds(proj.id());
            nodes.deleteByProject(proj.id());
            projects.delete(proj.id());
        });

        assertNull(projects.findById(proj.id()));
        // The row is gone (cascaded) even though we never called autoRefresh.remove(row.id()).
        assertNull(autoRefresh.findById(row.id()));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Builds a minimal v7 schema by hand (source_revision present, auto_refresh absent). */
    private static void buildV7Schema(Path dbPath) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            try (Statement s = conn.createStatement()) {
                s.execute("PRAGMA user_version = 7");
                s.execute("CREATE TABLE node_types (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
                s.execute("CREATE TABLE index_states (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
                s.execute("CREATE TABLE projects (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE, "
                    + "path TEXT NOT NULL, recursive INTEGER NOT NULL DEFAULT 1, root_node_id INTEGER, "
                    + "source_revision TEXT)");
                s.execute("CREATE TABLE nodes (id INTEGER PRIMARY KEY, project_id INTEGER NOT NULL, "
                    + "parent_id INTEGER, type_id INTEGER NOT NULL, state_id INTEGER NOT NULL, "
                    + "path TEXT NOT NULL UNIQUE, hash INTEGER, size_bytes INTEGER, mtime INTEGER, "
                    + "summary TEXT, version TEXT)");
                s.execute("CREATE TABLE chunks (id INTEGER PRIMARY KEY, file_id INTEGER NOT NULL, "
                    + "start_byte INTEGER NOT NULL, end_byte INTEGER NOT NULL, "
                    + "start_line INTEGER NOT NULL, end_line INTEGER NOT NULL, partial INTEGER NOT NULL DEFAULT 0)");
                s.execute("CREATE TABLE relations (id INTEGER PRIMARY KEY, project_id INTEGER NOT NULL, "
                    + "src_path TEXT NOT NULL, dst_path TEXT NOT NULL, kind TEXT NOT NULL, "
                    + "origin TEXT NOT NULL, created_at INTEGER NOT NULL)");
                s.execute("CREATE INDEX idx_relations_src ON relations(src_path)");
                s.execute("CREATE INDEX idx_relations_dst ON relations(dst_path)");
                s.execute("CREATE UNIQUE INDEX idx_relations_unique ON relations(project_id, src_path, dst_path, kind)");
                s.execute("CREATE VIRTUAL TABLE nodes_fts USING fts5(filename, path, tokenize='trigram')");
                s.execute("CREATE TABLE keyword_nodes (token TEXT NOT NULL, node_id INTEGER NOT NULL, PRIMARY KEY (token, node_id))");
                s.execute("CREATE INDEX idx_kw_node ON keyword_nodes(node_id)");
                s.execute("CREATE VIRTUAL TABLE keywords_fts USING fts5(token, tokenize='trigram')");
                s.execute("INSERT OR IGNORE INTO node_types (id, name) VALUES (1,'file'),(2,'dir'),(3,'book'),(4,'example'),(5,'docs')");
                s.execute("INSERT OR IGNORE INTO index_states (id, name) VALUES (1,'pending'),(2,'indexed'),(3,'stale'),(4,'error'),(5,'skipped')");
            }
        }
    }

    private static boolean tableExists(Path dbPath, String table) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery(
                 "SELECT 1 FROM sqlite_master WHERE type='table' AND name='" + table + "'")) {
            return rs.next();
        }
    }

    private static int getUserVersion(Path dbPath) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
