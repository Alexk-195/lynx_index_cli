// @file_purpose Regression tests (ticket 1690) for NodesFts.search with a source filter: correct results and FTS-driven query plan (no nodes scan).
// @keywords NodesFts find_files source filter CROSS JOIN query plan nodes_fts performance
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class NodesFtsSourceFilterTest {

    @TempDir
    Path tempDir;

    private Connection conn;
    private NodesFts fts;
    private long bigId, smallId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        fts = new NodesFts(conn);
        bigId = project("big");
        smallId = project("small");
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private long project(String name) throws Exception {
        Projects p = new Projects(conn);
        return p.ensureProject(name, "/tmp/" + name).id();
    }

    private long addFile(long projectId, String path) throws Exception {
        String filename = path.substring(path.lastIndexOf('/') + 1);
        long id;
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO nodes(project_id, type_id, state_id, path) VALUES (?,1,1,?)",
                java.sql.Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, projectId);
            ps.setString(2, path);
            ps.executeUpdate();
            try (var rs = ps.getGeneratedKeys()) { rs.next(); id = rs.getLong(1); }
        }
        fts.upsert(id, filename, path);
        return id;
    }

    @Test
    void sourceFilterReturnsOnlyThatSource() throws Exception {
        addFile(bigId, "big/drivers/mutex_a.c");
        addFile(smallId, "small/mutex_b.c");
        addFile(bigId, "big/mutex_c.c");

        List<NodesFts.Entry> big = fts.search("mutex", "big", 20);
        assertEquals(List.of("big/drivers/mutex_a.c", "big/mutex_c.c"),
            big.stream().map(NodesFts.Entry::path).toList());
        List<NodesFts.Entry> small = fts.search("mutex", "small", 20);
        assertEquals(1, small.size());
        assertEquals("small/mutex_b.c", small.get(0).path());
        assertEquals(3, fts.search("mutex", null, 20).size());
        assertEquals(3, fts.search("mutex", "big,small", 20).size());
        assertEquals(0, fts.search("mutex", "nosuch", 20).size());
    }

    @Test
    void limitAppliesAfterSourceFilter() throws Exception {
        for (int i = 0; i < 10; i++) addFile(smallId, "small/zz" + i + "_widget.c");
        for (int i = 0; i < 10; i++) addFile(bigId, "big/yy" + i + "_widget.c");
        assertEquals(3, fts.search("widget", "big", 3).size());
        assertEquals(10, fts.search("widget", "big", 50).size());
    }

    /**
     * Root cause of ticket 1690: the planner drove from projects -> nodes (every node of the project)
     * and probed the FTS table per node. The query must be FTS-driven: a source filter on a large
     * project with a rare token has to stay fast.
     */
    @Test
    void rareTokenInLargeSourceIsFast() throws Exception {
        conn.setAutoCommit(false);
        for (int i = 0; i < 60000; i++) addFile(bigId, "big/dir" + (i % 300) + "/file" + i + ".c");
        addFile(bigId, "big/dir1/rarequux.c");
        conn.commit();
        conn.setAutoCommit(true);

        long t0 = System.nanoTime();
        List<NodesFts.Entry> r = fts.search("rarequux", "big", 20);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(1, r.size());
        assertEquals(0, fts.search("nomatchzzz", "big", 20).size());
        assertTrue(ms < 1000, "source-filtered find_files too slow: " + ms + " ms");
    }
}
