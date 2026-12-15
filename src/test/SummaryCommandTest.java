// @file_purpose Tests for SummaryCommand and related Nodes.setSummary: hit, null/missing cases; uses in-memory SQLite
// @keywords summary Nodes setSummary findByPath summary-text schema-version DatabaseSchema
import lynxindex.Database;
import lynxindex.DatabaseSchema;
import lynxindex.Nodes;
import lynxindex.Projects;
import org.junit.jupiter.api.*;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

public class SummaryCommandTest {

    private Connection conn;
    private Nodes nodes;
    private Projects projects;

    @BeforeEach
    void setUp() throws Exception {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        DatabaseSchema.initializeSchema(conn);
        nodes    = new Nodes(conn);
        projects = new Projects(conn);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null && !conn.isClosed()) conn.close();
    }

    // -------------------------------------------------------------------------
    // Schema migration guard
    // -------------------------------------------------------------------------

    /**
     * Pins the current schema version so a bump has to be acknowledged deliberately
     * (and paired with a migration) rather than slipping through unnoticed.
     * The version is deliberately NOT in the method name — the previous name encoded
     * "6", went stale when the schema moved to 7, and the failure sat unnoticed.
     */
    @Test
    void schemaVersion_matchesCurrent() {
        assertEquals(23, DatabaseSchema.SCHEMA_VERSION,
            "Schema version changed — update this guard and ensure a migration exists");
    }

    // -------------------------------------------------------------------------
    // Nodes.setSummary + findByPath reads it back
    // -------------------------------------------------------------------------

    @Test
    void setSummary_roundtrips_summaryText() throws Exception {
        long projectId = insertProject("myproj");
        Nodes.UpsertResult res = nodes.addOrUpdate(projectId, null, Nodes.TYPE_DIR,
            "myproj", null, null);
        long nodeId = res.entry().id();

        nodes.setSummary(nodeId, "This module handles HTTP request routing.");

        Nodes.Entry entry = nodes.findById(nodeId);
        assertNotNull(entry);
        assertEquals("This module handles HTTP request routing.", entry.summary());
    }

    @Test
    void setSummary_null_clearsExistingSummary() throws Exception {
        long projectId = insertProject("proj2");
        Nodes.UpsertResult res = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE,
            "proj2/foo.c", 100L, null);
        long nodeId = res.entry().id();

        nodes.setSummary(nodeId, "Initial summary.");
        nodes.setSummary(nodeId, null);

        Nodes.Entry entry = nodes.findById(nodeId);
        assertNotNull(entry);
        assertNull(entry.summary(), "Summary should be null after clearing");
    }

    // -------------------------------------------------------------------------
    // findByPath: summary present vs absent
    // -------------------------------------------------------------------------

    @Test
    void findByPath_summaryPresent_returnsText() throws Exception {
        long projectId = insertProject("proj3");
        Nodes.UpsertResult res = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE,
            "proj3/bar.py", null, null);
        nodes.setSummary(res.entry().id(), "Parses YAML configuration files.");

        Nodes.Entry found = nodes.findByPath("proj3/bar.py");
        assertNotNull(found);
        assertEquals("Parses YAML configuration files.", found.summary());
    }

    @Test
    void findByPath_summaryAbsent_returnsNull() throws Exception {
        long projectId = insertProject("proj4");
        nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "proj4/baz.c", null, null);

        Nodes.Entry found = nodes.findByPath("proj4/baz.c");
        assertNotNull(found);
        assertNull(found.summary(), "Freshly inserted node should have null summary");
    }

    @Test
    void findByPath_unknownPath_returnsNull() throws Exception {
        Nodes.Entry found = nodes.findByPath("nonexistent/path.c");
        assertNull(found, "Should return null for unknown path");
    }

    // -------------------------------------------------------------------------
    // Insert: newly created node has null summary
    // -------------------------------------------------------------------------

    @Test
    void addOrUpdate_insertedNode_summaryIsNull() throws Exception {
        long projectId = insertProject("proj5");
        Nodes.UpsertResult res = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE,
            "proj5/new.c", null, null);
        assertNull(res.entry().summary(), "Newly inserted node must have null summary");
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private long insertProject(String name) throws Exception {
        return projects.ensureProject(name, "/tmp/" + name).id();
    }
}
