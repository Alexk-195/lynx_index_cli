// @file_purpose Tests for refresh command: new file added, changed file re-chunked, deleted file pruned, unchanged file skipped
// @keywords refresh add update remove unchanged prune re-chunk mtime summary nodes_fts Meilisearch push
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class RefreshCommandTest extends RefreshTestBase {

    // -------------------------------------------------------------------------
    // New file added
    // -------------------------------------------------------------------------

    @Test
    void newFileAdded_createsNodeAndChunks() throws Exception {
        Path f = writeFile("hello.c", makeLargeContent(2048));

        String out = run("refresh", "--dir", srcDir.toString(), "--source", "mylib");

        Nodes.Entry node = nodes.findByPath("mylib/hello.c");
        assertNotNull(node, "Expected node for hello.c after refresh");
        assertFalse(chunks.listByPath("mylib/hello.c").isEmpty(),
            "Expected chunks for hello.c after refresh");
    }

    @Test
    void newFileAdded_summaryReportsAdded() throws Exception {
        writeFile("foo.c", makeLargeContent(2048));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "src");

        assertTrue(out.contains("added=1"), "Expected added=1 in summary. Got: " + out);
        assertTrue(out.contains("unchanged=0"), "Expected unchanged=0 in summary. Got: " + out);
    }

    @Test
    void newFileAdded_projectCreated() throws Exception {
        writeFile("a.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "projx");

        assertNotNull(projects.findByName("projx"), "Expected project 'projx' to be created");
    }

    // -------------------------------------------------------------------------
    // Meilisearch has nothing to push when nothing changed
    // -------------------------------------------------------------------------

    /**
     * A refresh that changes nothing has no documents to push or delete. It still checks the
     * source against Meilisearch — that check is what repairs an index which went stale while
     * the files on disk did not change — but it must not push or delete anything, and it must
     * not tell the user Meilisearch is unavailable. Asserting on the reported work (rather than
     * on the absence of any Meili mention) keeps this valid whether or not a server is up.
     */
    @Test
    void noOpRefresh_hasNothingToPushOrDelete() throws Exception {
        writeFile("stable.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        assertTrue(out.contains("unchanged=1"), "Precondition: nothing changed. Got: " + out);
        assertFalse(out.contains("file(s) to push, 1"),
            "A no-op refresh must not delete any path. Got: " + out);
        assertFalse(out.contains("1 file(s) to push"),
            "A no-op refresh must not push any file. Got: " + out);
        assertFalse(out.contains("Meilisearch unavailable"),
            "Nothing to sync means no unavailability warning. Got: " + out);
    }

    /**
     * Touched-but-identical files take the metadata-only path (mtime updated, CRC matches, no
     * re-chunk). That produces no Meili documents either, so nothing must be pushed.
     */
    @Test
    void metadataOnlyRefresh_hasNothingToPush() throws Exception {
        Path f = writeFile("touched2.c", makeLargeContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        // Bump mtime without changing content → CRC still matches
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        assertTrue(out.contains("meta_only=1"), "Precondition: metadata-only. Got: " + out);
        assertFalse(out.contains("1 file(s) to push"),
            "A CRC-unchanged file must not be pushed. Got: " + out);
        assertFalse(out.contains("Meilisearch unavailable"),
            "Nothing to sync means no unavailability warning. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Changed file re-chunked
    // -------------------------------------------------------------------------

    @Test
    void changedFile_reChunked_staleChunksRemoved() throws Exception {
        Path f = writeFile("code.c", makeLargeContent(4096));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> firstChunks = chunks.listByPath("proj/code.c");
        assertTrue(firstChunks.size() >= 2, "Expected multiple chunks for 4 KB file");

        // Overwrite with smaller content + bump mtime
        Files.writeString(f, makeLargeContent(1200));
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> secondChunks = chunks.listByPath("proj/code.c");
        assertFalse(secondChunks.isEmpty(), "Expected chunks after re-index of smaller file");
        assertTrue(secondChunks.size() < firstChunks.size(),
            "Smaller file should have fewer chunks; before=" + firstChunks.size()
                + " after=" + secondChunks.size());
    }

    @Test
    void changedFile_summaryReportsUpdated() throws Exception {
        Path f = writeFile("mod.c", makeLargeContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Files.writeString(f, makeLargeContent(2048) + "\n// changed");
        Files.setLastModifiedTime(f, FileTime.fromMillis(2_000_000_000L));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("updated=1"), "Expected updated=1 in summary. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Deleted file pruned
    // -------------------------------------------------------------------------

    @Test
    void deletedFile_pruned_nodeAndChunksRemoved() throws Exception {
        Path f = writeFile("temp.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertNotNull(nodes.findByPath("proj/temp.c"), "Node must exist after first refresh");

        Files.delete(f);
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertNull(nodes.findByPath("proj/temp.c"), "Node must be gone after file deletion");
        assertTrue(chunks.listByPath("proj/temp.c").isEmpty(),
            "Chunks must be gone after file deletion");
    }

    @Test
    void deletedFile_summaryReportsRemoved() throws Exception {
        Path f = writeFile("gone.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Files.delete(f);
        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("removed=1"), "Expected removed=1 in summary. Got: " + out);
    }

    @Test
    void deletedFile_nodesFtsEntryRemoved() throws Exception {
        Path f = writeFile("fts_gone.c", makeLargeContent(2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        Files.delete(f);
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        // Verify via find_files: should return no results
        baos.reset();
        cli.initializeArgs(new String[]{"find_files", "fts_gone"});
        cli.runNonInteractive();
        String out = baos.toString();
        assertFalse(out.contains("fts_gone.c"), "nodes_fts entry should be removed. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // Unchanged file skipped
    // -------------------------------------------------------------------------

    @Test
    void unchangedFile_skipped_chunkIdsUnchanged() throws Exception {
        Path f = writeFile("stable.c", makeLargeContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        List<Chunks.Entry> firstChunks = chunks.listByPath("proj/stable.c");
        assertFalse(firstChunks.isEmpty());

        // Same mtime → refresh must skip re-indexing
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        List<Chunks.Entry> secondChunks = chunks.listByPath("proj/stable.c");

        assertEquals(firstChunks.size(), secondChunks.size(), "Chunk count must be stable");
        for (int i = 0; i < firstChunks.size(); i++) {
            assertEquals(firstChunks.get(i).id(), secondChunks.get(i).id(),
                "Chunk ids must be unchanged when file is skipped");
        }
    }

    @Test
    void unchangedFile_summaryReportsUnchanged() throws Exception {
        Path f = writeFile("nosig.c", makeLargeContent(2048));
        Files.setLastModifiedTime(f, FileTime.fromMillis(1_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        assertTrue(out.contains("unchanged=1"), "Expected unchanged=1. Got: " + out);
        assertTrue(out.contains("added=0"), "Expected added=0. Got: " + out);
        assertTrue(out.contains("updated=0"), "Expected updated=0. Got: " + out);
    }

}
