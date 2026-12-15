// @file_purpose Pins Nodes.addOrUpdate version semantics: 6-arg form leaves version untouched on update, 7-arg form compares and sets it.
// @keywords Nodes addOrUpdate upsert version untouched UpsertStatus UNCHANGED UPDATED 6-arg 7-arg
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class NodesAddOrUpdateVersionTest {

    @TempDir
    Path tempDir;

    private Nodes nodes;
    private long projectId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Projects projects = new Projects(Database.getConnection());
        nodes = new Nodes(Database.getConnection());
        projectId = Database.inTransaction(() ->
            projects.ensureWithRootNode("myrepo", tempDir.toString(), nodes)).id();
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    @Test
    void sixArgUpdateLeavesVersionUntouched() throws Exception {
        nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "myrepo/a.txt", 10L, 1000L, "1.0");

        Nodes.UpsertResult r = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "myrepo/a.txt", 20L, 2000L);

        assertEquals(Nodes.UpsertStatus.UPDATED, r.status());
        assertEquals("1.0", r.entry().version());
        assertEquals("1.0", nodes.findByPath("myrepo/a.txt").version());
        assertEquals(20L, nodes.findByPath("myrepo/a.txt").sizeBytes());
    }

    @Test
    void sevenArgSetsAndComparesVersion() throws Exception {
        nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "myrepo/b.txt", 10L, 1000L);
        assertNull(nodes.findByPath("myrepo/b.txt").version());

        Nodes.UpsertResult r = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "myrepo/b.txt", 10L, 1000L, "2.0");
        assertEquals(Nodes.UpsertStatus.UPDATED, r.status());
        assertEquals("2.0", nodes.findByPath("myrepo/b.txt").version());

        r = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "myrepo/b.txt", 10L, 1000L, "2.0");
        assertEquals(Nodes.UpsertStatus.UNCHANGED, r.status());

        // 6-arg with identical fields is UNCHANGED regardless of the stored version
        r = nodes.addOrUpdate(projectId, null, Nodes.TYPE_FILE, "myrepo/b.txt", 10L, 1000L);
        assertEquals(Nodes.UpsertStatus.UNCHANGED, r.status());
        assertEquals("2.0", nodes.findByPath("myrepo/b.txt").version());
    }
}
