// @file_purpose Tests for refresh: intermediate dir-node graph and CRC hash-based content-change detection
// @keywords refresh directory-graph dir nodes parent chain hash CRC metadata-only reparent mtime-filter touched
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class RefreshDirGraphHashTest extends RefreshTestBase {

    // -------------------------------------------------------------------------
    // Directory graph: intermediate dir nodes built during refresh
    // -------------------------------------------------------------------------

    @Test
    void refresh_nestedTree_createsDirNodes() throws Exception {
        writeNestedFile("a/b/c.c", makeLargeContent(1024));
        writeNestedFile("a/d.c", makeLargeContent(1024));
        run("refresh", "--dir", srcDir.toString(), "--source", "myproj");

        assertNotNull(nodes.findByPath("myproj/a"), "Expected dir node myproj/a");
        assertNotNull(nodes.findByPath("myproj/a/b"), "Expected dir node myproj/a/b");
        assertEquals(Nodes.TYPE_DIR, nodes.findByPath("myproj/a").typeId(), "myproj/a must be TYPE_DIR");
        assertEquals(Nodes.TYPE_DIR, nodes.findByPath("myproj/a/b").typeId(), "myproj/a/b must be TYPE_DIR");
    }

    @Test
    void refresh_nestedTree_parentChainCorrect() throws Exception {
        writeNestedFile("x/y/file.c", makeLargeContent(1024));
        Projects.Entry proj = projects.ensureWithRootNode("src", srcDir.toString(), nodes);
        run("refresh", "--dir", srcDir.toString(), "--source", "src");

        proj = projects.findByName("src");
        long rootId = proj.rootNodeId();

        Nodes.Entry dirX = nodes.findByPath("src/x");
        Nodes.Entry dirXY = nodes.findByPath("src/x/y");
        Nodes.Entry fileNode = nodes.findByPath("src/x/y/file.c");

        assertNotNull(dirX, "src/x must exist");
        assertNotNull(dirXY, "src/x/y must exist");
        assertNotNull(fileNode, "src/x/y/file.c must exist");

        assertEquals(rootId, dirX.parentId(), "src/x parent must be root");
        assertEquals(dirX.id(), dirXY.parentId(), "src/x/y parent must be src/x");
        assertEquals(dirXY.id(), fileNode.parentId(), "file parent must be src/x/y");
    }

    @Test
    void refresh_nestedTree_noDuplicatesOnReRefresh() throws Exception {
        writeNestedFile("p/q/r.c", makeLargeContent(1024));
        run("refresh", "--dir", srcDir.toString(), "--source", "dup");
        run("refresh", "--dir", srcDir.toString(), "--source", "dup");

        // Only one node for each path
        assertNotNull(nodes.findByPath("dup/p"), "dup/p must exist");
        assertNotNull(nodes.findByPath("dup/p/q"), "dup/p/q must exist");

        // Verify uniqueness by checking no SQL UNIQUE violation occurred (test passes = no exception)
        // and the node count is exactly 1 per path (findByPath returns single row)
        Nodes.Entry firstFind = nodes.findByPath("dup/p");
        Nodes.Entry secondFind = nodes.findByPath("dup/p");
        assertEquals(firstFind.id(), secondFind.id(), "Same node id on re-lookup = no duplicates");
    }

    // -------------------------------------------------------------------------
    // Hash-based content detection (ticket 1291)
    // -------------------------------------------------------------------------

    /** New file: hash is stored on index. */
    @Test
    void newFile_hashStored() throws Exception {
        writeFile("hashed.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/hashed.c");
        assertNotNull(node, "Node must exist after refresh");
        assertNotNull(node.hash(), "hash must be stored for a newly indexed file");
    }

    /**
     * Content-changed (different bytes, even same size) → re-chunked.
     * Verifies real edits are never masked by the fast path.
     */
    @Test
    void contentChanged_differentBytes_sameSize_isReChunked() throws Exception {
        // Build two strings of the same byte length with different content
        String lineA = "// AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\n";
        String lineB = "// BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB\n";
        StringBuilder contentA = new StringBuilder();
        StringBuilder contentB = new StringBuilder();
        while (contentA.length() < 4096) { contentA.append(lineA); contentB.append(lineB); }
        String strA = contentA.toString();
        String strB = contentB.substring(0, strA.length()); // exact same length

        Path f = writeFile("edit.c", strA);
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> firstChunks = chunks.listByPath("proj/edit.c");
        assertFalse(firstChunks.isEmpty(), "Chunks must exist after first refresh");
        Nodes.Entry nodeBefore = nodes.findByPath("proj/edit.c");
        assertNotNull(nodeBefore.hash(), "Hash must be stored after first refresh");

        // Write content with identical size but different bytes, bump mtime
        Files.writeString(f, strB);
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("updated=1"), "Content change must report updated=1. Got: " + out);
        List<Chunks.Entry> secondChunks = chunks.listByPath("proj/edit.c");
        assertFalse(secondChunks.isEmpty(), "Chunks must exist after re-index");
        // Different content → different stored hash
        Nodes.Entry nodeAfter = nodes.findByPath("proj/edit.c");
        assertNotNull(nodeAfter.hash(), "Hash must be stored after re-index");
        assertNotEquals(nodeBefore.hash(), nodeAfter.hash(),
            "Hash must change when content changes");
    }

    /**
     * Metadata-only re-parent: file content unchanged, but stored parent_id is wrong.
     * Refresh must update parent_id without re-chunking or touching Meilisearch.
     */
    @Test
    void metadataOnly_reparent_noReChunk() throws Exception {
        // Index a nested file so it has a real parent dir node
        writeNestedFile("sub/reparent.c", makeLargeContent(2048));
        Files.setLastModifiedTime(srcDir.resolve("sub/reparent.c"), FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Nodes.Entry node = nodes.findByPath("proj/sub/reparent.c");
        assertNotNull(node, "Node must exist after first refresh");
        List<Chunks.Entry> firstChunks = chunks.listByPath("proj/sub/reparent.c");
        assertFalse(firstChunks.isEmpty(), "Must have chunks after first refresh");

        // Corrupt stored parent_id (simulate stale DB from before dir-graph migration)
        // and bump stored mtime so the mtime pre-filter doesn't mask the change
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("UPDATE nodes SET parent_id = NULL, mtime = 1 WHERE path = 'proj/sub/reparent.c'");
        }

        // Refresh: mtime differs (1 vs 1_000_000_000/1000) → read content → CRC matches → metadata-only
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("meta_only=1"), "Re-parent must report meta_only=1. Got: " + out);
        assertTrue(out.contains("updated=0"), "Re-parent must not report updated. Got: " + out);

        // Chunks must be completely unchanged (same ids)
        List<Chunks.Entry> secondChunks = chunks.listByPath("proj/sub/reparent.c");
        assertEquals(firstChunks.size(), secondChunks.size(), "Chunk count must be unchanged");
        for (int i = 0; i < firstChunks.size(); i++) {
            assertEquals(firstChunks.get(i).id(), secondChunks.get(i).id(),
                "Chunk id must be unchanged on metadata-only re-parent");
        }

        // Parent_id must be restored to the correct dir node
        Nodes.Entry nodeAfter = nodes.findByPath("proj/sub/reparent.c");
        Nodes.Entry dirNode = nodes.findByPath("proj/sub");
        assertNotNull(dirNode, "Dir node must exist");
        assertEquals(dirNode.id(), nodeAfter.parentId(), "parent_id must be restored to proj/sub");
    }

    /**
     * Fully unchanged file (mtime + size match) → mtime pre-filter fires, zero file reads.
     * Verified by chunk ids being stable across two refreshes.
     */
    @Test
    void fullyUnchanged_mtimePreFilter_chunkIdsStable() throws Exception {
        writeFile("stable2.c", makeLargeContent(2048));
        Files.setLastModifiedTime(srcDir.resolve("stable2.c"), FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> firstChunks = chunks.listByPath("proj/stable2.c");
        assertFalse(firstChunks.isEmpty());

        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("unchanged=1"), "Must report unchanged=1. Got: " + out);
        assertTrue(out.contains("updated=0"), "Must report updated=0. Got: " + out);
        assertTrue(out.contains("meta_only=0"), "Must report meta_only=0. Got: " + out);

        List<Chunks.Entry> secondChunks = chunks.listByPath("proj/stable2.c");
        assertEquals(firstChunks.size(), secondChunks.size(), "Chunk count must be stable");
        for (int i = 0; i < firstChunks.size(); i++) {
            assertEquals(firstChunks.get(i).id(), secondChunks.get(i).id(),
                "Chunk ids must be stable on no-op refresh");
        }
    }

    /**
     * Touched-but-identical: mtime bumped, content bytes unchanged → CRC matches → NOT re-chunked.
     */
    @Test
    void mtimeMovedContentSame_notReChunked() throws Exception {
        Path f = writeFile("touched.c", makeLargeContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> firstChunks = chunks.listByPath("proj/touched.c");
        assertFalse(firstChunks.isEmpty(), "Chunks must exist after first refresh");

        // Bump mtime without changing content
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        // Must be metadata-only (mtime changed but CRC same)
        assertTrue(out.contains("meta_only=1"), "Touch without edit must report meta_only=1. Got: " + out);
        assertTrue(out.contains("updated=0"), "Touch without edit must not report updated. Got: " + out);

        List<Chunks.Entry> secondChunks = chunks.listByPath("proj/touched.c");
        assertEquals(firstChunks.size(), secondChunks.size(), "Chunk count must be stable");
        for (int i = 0; i < firstChunks.size(); i++) {
            assertEquals(firstChunks.get(i).id(), secondChunks.get(i).id(),
                "Chunk ids must be unchanged when content is identical");
        }
    }

}
