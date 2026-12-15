// @file_purpose Tests for v6→v7 schema migration: source_revision column on projects table.
// @keywords DatabaseSchema migration v6 v7 source_revision git revision PRAGMA user_version
import lynxindex.*;
import lynxindex.refresh.GitRevision;
import java.sql.SQLException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class DatabaseSchemaV6toV7Test {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    // -------------------------------------------------------------------------
    // Migration: v6 DB gains source_revision column
    // -------------------------------------------------------------------------

    @Test
    void migration_v6ToV7_addsSourceRevisionColumn() throws Exception {
        Path dbPath = tempDir.resolve("v6.db");

        // Build a minimal v6 schema by hand (no source_revision column)
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            try (Statement s = conn.createStatement()) {
                s.execute("PRAGMA user_version = 6");
                s.execute("CREATE TABLE node_types (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
                s.execute("CREATE TABLE index_states (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
                s.execute("CREATE TABLE projects (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE, "
                    + "path TEXT NOT NULL, recursive INTEGER NOT NULL DEFAULT 1, root_node_id INTEGER)");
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

        // Assert column is absent before migration
        assertFalse(columnExists(dbPath, "projects", "source_revision"),
            "source_revision should not exist before migration");

        // Open through DatabaseSchema — triggers migration to v7
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        assertTrue(columnExists(dbPath, "projects", "source_revision"),
            "source_revision should exist after v6→v7 migration");
        assertEquals(DatabaseSchema.SCHEMA_VERSION, getUserVersion(dbPath), "user_version should be current after migration chain");
    }

    @Test
    void migration_v6ToV7_idempotent_columnAlreadyPresent() throws Exception {
        Path dbPath = tempDir.resolve("v6_already_migrated.db");

        // Simulate a DB where the column already exists but version is still 6
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath)) {
            try (Statement s = conn.createStatement()) {
                s.execute("PRAGMA user_version = 6");
                s.execute("CREATE TABLE node_types (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
                s.execute("CREATE TABLE index_states (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)");
                s.execute("CREATE TABLE projects (id INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE, "
                    + "path TEXT NOT NULL, recursive INTEGER NOT NULL DEFAULT 1, "
                    + "root_node_id INTEGER, source_revision TEXT)"); // already has column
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

        // Should not throw even though column is already present
        assertDoesNotThrow(() -> Database.initialize(new LynxIndexConfiguration(), dbPath.toString()));
        assertEquals(DatabaseSchema.SCHEMA_VERSION, getUserVersion(dbPath));
    }

    // -------------------------------------------------------------------------
    // Fresh DB: source_revision column exists from schema.sql
    // -------------------------------------------------------------------------

    @Test
    void freshDb_hasSourceRevisionColumn() throws Exception {
        Path dbPath = tempDir.resolve("fresh.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        assertTrue(columnExists(dbPath, "projects", "source_revision"),
            "Fresh DB should have source_revision column");
        assertEquals(DatabaseSchema.SCHEMA_VERSION, getUserVersion(dbPath));
    }

    // -------------------------------------------------------------------------
    // DAL: updateSourceRevision / read back via findByName
    // -------------------------------------------------------------------------

    @Test
    void updateSourceRevision_roundTrip() throws Exception {
        Path dbPath = tempDir.resolve("dal.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);
        Nodes nodes = new Nodes(conn);

        Projects.Entry proj = Database.inTransaction(() ->
            projects.ensureWithRootNode("myrepo", "/some/path", nodes));

        assertNull(proj.sourceRevision(), "sourceRevision should start NULL");

        projects.updateSourceRevision(proj.id(), "abc123def456");
        Projects.Entry found = projects.findByName("myrepo");
        assertNotNull(found);
        assertEquals("abc123def456", found.sourceRevision());
    }

    @Test
    void updateSourceRevision_dirty_suffix() throws Exception {
        Path dbPath = tempDir.resolve("dirty.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);
        Nodes nodes = new Nodes(conn);

        Projects.Entry proj = Database.inTransaction(() ->
            projects.ensureWithRootNode("dirtysrc", "/some/dirty/path", nodes));

        projects.updateSourceRevision(proj.id(), "deadbeef-dirty");
        Projects.Entry found = projects.findByName("dirtysrc");
        assertNotNull(found);
        assertEquals("deadbeef-dirty", found.sourceRevision());
    }

    @Test
    void updateSourceRevision_null_forNonGitSource() throws Exception {
        Path dbPath = tempDir.resolve("nongit.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);
        Nodes nodes = new Nodes(conn);

        Projects.Entry proj = Database.inTransaction(() ->
            projects.ensureWithRootNode("books", "/library/books", nodes));

        // Non-git source: explicitly set NULL
        projects.updateSourceRevision(proj.id(), null);
        Projects.Entry found = projects.findByName("books");
        assertNotNull(found);
        assertNull(found.sourceRevision(), "Non-git source should have NULL revision");
    }

    // -------------------------------------------------------------------------
    // resolveGitRevision: non-git directory returns null
    // -------------------------------------------------------------------------

    @Test
    void resolveGitRevision_nonGitDir_returnsNull() throws Exception {
        Path nonGit = tempDir.resolve("notarepo");
        Files.createDirectories(nonGit);

        String revision = GitRevision.resolveGitRevision(nonGit);
        assertNull(revision, "Non-git directory should return null revision");
    }

    @Test
    void resolveGitRevision_gitDir_returnsShaNonNull() throws Exception {
        // The project root is a git repo — use it to test the happy path.
        Path projectRoot = Path.of(System.getProperty("user.dir"));
        // Only run if we're actually inside a git repo (graceful skip if not)
        Process check = new ProcessBuilder("git", "rev-parse", "--is-inside-work-tree")
            .directory(projectRoot.toFile()).redirectErrorStream(true).start();
        check.waitFor();
        if (check.exitValue() != 0) return; // not in a git repo, skip

        String revision = GitRevision.resolveGitRevision(projectRoot);
        assertNotNull(revision, "Git directory should return a non-null revision");
        assertTrue(revision.matches("[0-9a-f]{40}(-dirty)?"),
            "Revision should be a 40-char SHA with optional -dirty suffix. Got: " + revision);
    }

    // -------------------------------------------------------------------------
    // listAllWithCounts includes sourceRevision
    // -------------------------------------------------------------------------

    @Test
    void listAllWithCounts_includesSourceRevision() throws Exception {
        Path dbPath = tempDir.resolve("counts.db");
        Database.initialize(new LynxIndexConfiguration(), dbPath.toString());

        Connection conn = Database.getConnection();
        Projects projects = new Projects(conn);
        Nodes nodes = new Nodes(conn);

        Projects.Entry proj = Database.inTransaction(() ->
            projects.ensureWithRootNode("testrepo", "/test/path", nodes));
        projects.updateSourceRevision(proj.id(), "cafebabe");

        var summaries = projects.listAllWithCounts();
        assertEquals(1, summaries.size());
        assertEquals("cafebabe", summaries.get(0).sourceRevision());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static boolean columnExists(Path dbPath, String table, String column) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) return true;
            }
        }
        return false;
    }

    private static int getUserVersion(Path dbPath) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             Statement s = conn.createStatement();
             ResultSet rs = s.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
