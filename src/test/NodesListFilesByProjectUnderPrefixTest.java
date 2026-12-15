// @file_purpose Tests for Nodes.listFilesByProjectUnderPrefix: SQL-level prefix range scan for scoped auto-refresh.
// @keywords listFilesByProjectUnderPrefix prefix range scan EXPLAIN QUERY PLAN UNIQUE index scoped refresh sibling src2
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.ResultSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class NodesListFilesByProjectUnderPrefixTest {

    @TempDir
    Path tempDir;

    private Connection conn;
    private Projects projects;
    private Nodes nodes;
    private long projectId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        projects = new Projects(conn);
        nodes = new Nodes(conn);
        projectId = Database.inTransaction(() ->
            projects.ensureWithRootNode("myrepo", tempDir.toString(), nodes)).id();
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private void addFile(String path) throws SQLException {
        Database.inTransaction(() ->
            nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, path, 10L, 1000L));
    }

    // -------------------------------------------------------------------------
    // Prefix filtering
    // -------------------------------------------------------------------------

    @Test
    void returnsOnlyNodesUnderPrefix() throws Exception {
        addFile("myrepo/src/a.c");
        addFile("myrepo/src/sub/b.c");
        addFile("myrepo/docs/readme.md");

        List<Nodes.Entry> result = nodes.listFilesByProjectUnderPrefix(projectId, "myrepo/src/");
        List<String> paths = result.stream().map(Nodes.Entry::path).sorted().toList();
        assertEquals(List.of("myrepo/src/a.c", "myrepo/src/sub/b.c"), paths);
    }

    @Test
    void excludesSiblingThatMerelySharesPrefixCharacters() throws Exception {
        addFile("myrepo/src/a.c");
        addFile("myrepo/src2/b.c");

        List<Nodes.Entry> result = nodes.listFilesByProjectUnderPrefix(projectId, "myrepo/src/");
        List<String> paths = result.stream().map(Nodes.Entry::path).toList();
        assertEquals(List.of("myrepo/src/a.c"), paths);
    }

    @Test
    void emptyWhenNothingUnderPrefix() throws Exception {
        addFile("myrepo/docs/readme.md");

        List<Nodes.Entry> result = nodes.listFilesByProjectUnderPrefix(projectId, "myrepo/src/");
        assertTrue(result.isEmpty());
    }

    @Test
    void scopesToProject() throws Exception {
        long otherProjectId = Database.inTransaction(() ->
            projects.ensureWithRootNode("other", tempDir.resolve("other").toString(), nodes)).id();
        Database.inTransaction(() ->
            nodes.addOrUpdate(otherProjectId, null, Nodes.TYPE_FILE, "other/src/z.c", 10L, 1000L));
        addFile("myrepo/src/a.c");

        List<Nodes.Entry> result = nodes.listFilesByProjectUnderPrefix(projectId, "myrepo/src/");
        assertEquals(1, result.size());
        assertEquals("myrepo/src/a.c", result.get(0).path());
    }

    @Test
    void rejectsPrefixWithoutTrailingSlash() {
        assertThrows(IllegalArgumentException.class, () ->
            nodes.listFilesByProjectUnderPrefix(projectId, "myrepo/src"));
    }

    // -------------------------------------------------------------------------
    // EXPLAIN QUERY PLAN: confirms the range scan uses an index, not a full table scan.
    //
    // Finding (recorded per #1592's acceptance criteria): the plain nodes.path UNIQUE
    // constraint alone is NOT enough — for this query shape (project_id equality AND a path
    // range), SQLite's planner prefers idx_nodes_project (project_id-only) over the path
    // UNIQUE autoindex, which would scan every node in the project rather than just the
    // prefix range. The explicit composite index idx_nodes_project_path(project_id, path)
    // added in the v7→v8 migration (DatabaseSchema.migrateV7toV8) is what makes the planner
    // do the range scan directly; this test pins that index as the one actually chosen.
    // -------------------------------------------------------------------------

    @Test
    void queryPlan_usesCompositeIndexForPrefixRangeScan() throws Exception {
        addFile("myrepo/src/a.c");

        String sql = "SELECT id, project_id, parent_id, type_id, state_id, path, size_bytes, mtime, hash, summary, version "
            + "FROM nodes WHERE project_id = " + projectId + " AND type_id = " + Nodes.TYPE_FILE
            + " AND path >= 'myrepo/src/' AND path < 'myrepo/src0' ORDER BY path";

        StringBuilder plan = new StringBuilder();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("EXPLAIN QUERY PLAN " + sql)) {
            while (rs.next()) {
                plan.append(rs.getString("detail")).append('\n');
            }
        }
        String planText = plan.toString();
        assertTrue(planText.contains("idx_nodes_project_path"),
            "Expected the composite (project_id, path) index to be used, got:\n" + planText);
        assertFalse(planText.toUpperCase().contains("SCAN NODES"),
            "Query plan should not be a full table scan:\n" + planText);
    }
}
