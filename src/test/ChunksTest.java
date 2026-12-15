// @file_purpose Unit tests for Chunks DAL: add/list/remove/count with database integration
// @keywords Chunks DAL listByNode replaceForNode countBySource startByte endByte partial
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ChunksTest {

    @TempDir
    Path tempDir;

    private Connection conn;
    private Projects projects;
    private Nodes nodes;
    private Chunks chunks;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        projects = new Projects(conn);
        nodes = new Nodes(conn);
        chunks = new Chunks(conn);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    // Helper: insert a minimal project + root node + file node, return the file node id
    private long insertFileNode(String sourceName, String filePath) throws Exception {
        Projects.Entry proj = Database.inTransaction(() ->
            projects.ensureWithRootNode(sourceName, "/tmp/" + sourceName, nodes));
        Nodes.UpsertResult result = Database.inTransaction(() ->
            nodes.addOrUpdate(proj.id(), proj.rootNodeId(), Nodes.TYPE_FILE,
                              sourceName + "/" + filePath, 100L, 0L));
        return result.entry().id();
    }

    // -------------------------------------------------------------------------
    // count()
    // -------------------------------------------------------------------------

    @Test
    void count_emptyTable_returnsZero() throws Exception {
        assertEquals(0, chunks.count());
    }

    // -------------------------------------------------------------------------
    // add() + listByNode()
    // -------------------------------------------------------------------------

    @Test
    void add_singleChunk_roundTrips() throws Exception {
        long fileId = insertFileNode("proj", "file.c");

        Chunks.Entry e = Database.inTransaction(() ->
            chunks.add(fileId, 0L, 512L, 1, 20, false));

        assertNotNull(e);
        assertTrue(e.id() > 0);
        assertEquals(fileId, e.fileId());
        assertEquals(0L, e.startByte());
        assertEquals(512L, e.endByte());
        assertEquals(1, e.startLine());
        assertEquals(20, e.endLine());
        assertFalse(e.partial());
        assertEquals(1, chunks.count());
    }

    @Test
    void add_partialChunk_partialFlagStored() throws Exception {
        long fileId = insertFileNode("proj", "big.c");
        Chunks.Entry e = Database.inTransaction(() ->
            chunks.add(fileId, 2048L, 3000L, 5, 5, true));
        assertTrue(e.partial());
    }

    @Test
    void listByNode_returnsChunksOrderedByStartByte() throws Exception {
        long fileId = insertFileNode("proj", "src.c");
        Database.inTransaction(() -> {
            chunks.add(fileId, 1024L, 2048L, 21, 40, false);
            chunks.add(fileId, 0L, 1024L, 1, 20, false);
        });

        List<Chunks.Entry> list = chunks.listByNode(fileId);
        assertEquals(2, list.size());
        assertEquals(0L, list.get(0).startByte());
        assertEquals(1024L, list.get(1).startByte());
    }

    @Test
    void listByNode_unknownNode_returnsEmpty() throws Exception {
        assertTrue(chunks.listByNode(999999L).isEmpty());
    }

    // -------------------------------------------------------------------------
    // listByPath()
    // -------------------------------------------------------------------------

    @Test
    void listByPath_returnsChunksForThatPath() throws Exception {
        long fileId = insertFileNode("myproject", "main.c");
        Database.inTransaction(() -> {
            chunks.add(fileId, 0L, 500L, 1, 10, false);
            chunks.add(fileId, 400L, 900L, 8, 18, false);
        });

        List<Chunks.Entry> list = chunks.listByPath("myproject/main.c");
        assertEquals(2, list.size());
    }

    @Test
    void listByPath_unknownPath_returnsEmpty() throws Exception {
        assertTrue(chunks.listByPath("no/such/file.c").isEmpty());
    }

    @Test
    void listByPath_doesNotReturnChunksFromOtherFiles() throws Exception {
        long f1 = insertFileNode("proj", "a.c");
        long f2 = insertFileNode("proj", "b.c");
        Database.inTransaction(() -> {
            chunks.add(f1, 0L, 100L, 1, 5, false);
            chunks.add(f2, 0L, 100L, 1, 5, false);
        });

        assertEquals(1, chunks.listByPath("proj/a.c").size());
        assertEquals(1, chunks.listByPath("proj/b.c").size());
    }

    // -------------------------------------------------------------------------
    // removeByPath()
    // -------------------------------------------------------------------------

    @Test
    void removeByPath_deletesAllChunksForThatPath() throws Exception {
        long fileId = insertFileNode("proj", "del.c");
        Database.inTransaction(() -> {
            chunks.add(fileId, 0L, 100L, 1, 5, false);
            chunks.add(fileId, 50L, 150L, 3, 8, false);
        });
        assertEquals(2, chunks.count());

        Database.inTransaction(() -> chunks.removeByPath("proj/del.c"));
        assertEquals(0, chunks.count());
    }

    @Test
    void removeByPath_unknownPath_isNoOp() throws Exception {
        // Must not throw
        Database.inTransaction(() -> chunks.removeByPath("proj/phantom.c"));
        assertEquals(0, chunks.count());
    }

    @Test
    void removeByPath_onlyRemovesTargetFile() throws Exception {
        long f1 = insertFileNode("proj", "keep.c");
        long f2 = insertFileNode("proj", "remove.c");
        Database.inTransaction(() -> {
            chunks.add(f1, 0L, 100L, 1, 5, false);
            chunks.add(f2, 0L, 100L, 1, 5, false);
        });
        Database.inTransaction(() -> chunks.removeByPath("proj/remove.c"));
        assertEquals(1, chunks.count());
        assertEquals(1, chunks.listByPath("proj/keep.c").size());
    }

    // -------------------------------------------------------------------------
    // replaceForNode() — id-stable re-chunk
    // -------------------------------------------------------------------------

    private static Chunker.Chunk piece(int startLine, int endLine, long startByte, long endByte) {
        return new Chunker.Chunk(startLine, endLine, startByte, endByte, "text", false);
    }

    @Test
    void replaceForNode_sameChunkCount_reusesAllIds() throws Exception {
        long fileId = insertFileNode("proj", "same.c");
        Database.inTransaction(() -> {
            chunks.add(fileId, 0L, 100L, 1, 5, false);
            chunks.add(fileId, 100L, 200L, 6, 10, false);
        });
        List<Long> before = chunks.listByNode(fileId).stream().map(Chunks.Entry::id).toList();

        Chunks.ReplaceResult res = Database.inTransaction(() -> chunks.replaceForNode(fileId,
            List.of(piece(1, 4, 0L, 80L), piece(5, 9, 80L, 190L))));

        assertEquals(before, res.currentIds(), "Chunk ids must survive a re-chunk");
        assertTrue(res.droppedIds().isEmpty(), "Nothing is orphaned when the count is unchanged");
        List<Chunks.Entry> after = chunks.listByNode(fileId);
        assertEquals(2, after.size());
        assertEquals(80L, after.get(0).endByte(), "Row must carry the new offsets");
        assertEquals(9, after.get(1).endLine());
    }

    @Test
    void replaceForNode_fewerChunks_dropsSurplusIds() throws Exception {
        long fileId = insertFileNode("proj", "shrink.c");
        Database.inTransaction(() -> {
            chunks.add(fileId, 0L, 100L, 1, 5, false);
            chunks.add(fileId, 100L, 200L, 6, 10, false);
            chunks.add(fileId, 200L, 300L, 11, 15, false);
        });
        List<Long> before = chunks.listByNode(fileId).stream().map(Chunks.Entry::id).toList();

        Chunks.ReplaceResult res = Database.inTransaction(() ->
            chunks.replaceForNode(fileId, List.of(piece(1, 4, 0L, 60L))));

        assertEquals(List.of(before.get(0)), res.currentIds());
        assertEquals(List.of(before.get(1), before.get(2)), res.droppedIds(),
            "Surplus ids must be reported so their Meili docs can be deleted");
        assertEquals(1, chunks.listByNode(fileId).size());
    }

    @Test
    void replaceForNode_moreChunks_appendsNewIds() throws Exception {
        long fileId = insertFileNode("proj", "grow.c");
        Database.inTransaction(() -> chunks.add(fileId, 0L, 100L, 1, 5, false));
        long firstId = chunks.listByNode(fileId).get(0).id();

        Chunks.ReplaceResult res = Database.inTransaction(() -> chunks.replaceForNode(fileId,
            List.of(piece(1, 5, 0L, 100L), piece(6, 10, 100L, 200L), piece(11, 12, 200L, 240L))));

        assertEquals(3, res.currentIds().size());
        assertEquals(firstId, res.currentIds().get(0), "Existing row keeps its id");
        assertTrue(res.droppedIds().isEmpty());
        assertEquals(3, chunks.listByNode(fileId).size());
    }

    @Test
    void replaceForNode_emptyChunking_dropsEveryRow() throws Exception {
        long fileId = insertFileNode("proj", "empty.c");
        Database.inTransaction(() -> chunks.add(fileId, 0L, 100L, 1, 5, false));

        Chunks.ReplaceResult res = Database.inTransaction(() ->
            chunks.replaceForNode(fileId, List.of()));

        assertTrue(res.currentIds().isEmpty());
        assertEquals(1, res.droppedIds().size());
        assertEquals(0, chunks.count());
    }

    // -------------------------------------------------------------------------
    // countBySource() — SQLite side of the refresh drift check
    // -------------------------------------------------------------------------

    @Test
    void countBySource_countsOnlyThatSource() throws Exception {
        long a = insertFileNode("alpha", "a.c");
        long b = insertFileNode("beta", "b.c");
        Database.inTransaction(() -> {
            chunks.add(a, 0L, 100L, 1, 5, false);
            chunks.add(a, 100L, 200L, 6, 9, false);
            chunks.add(b, 0L, 100L, 1, 5, false);
        });
        assertEquals(2, chunks.countBySource("alpha"));
        assertEquals(1, chunks.countBySource("beta"));
        assertEquals(0, chunks.countBySource("nosuch"));
    }
}
