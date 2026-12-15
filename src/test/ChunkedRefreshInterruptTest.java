// @file_purpose Ticket 1975 test: a refresh stopped at any chunk boundary leaves the DB consistent and the next refresh completes
// @keywords chunked refresh interrupt chunk boundary consistency foreign key integrity nodes_fts crc32 refreshOneSource
import lynxindex.*;
import lynxindex.commands.RefreshCommand;
import lynxindex.refresh.MeiliGate;
import org.junit.jupiter.api.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** Ticket 1975 (e): interrupt a chunked refresh at chunk boundaries. Fixture: {@link GateTestBase}. */
@org.junit.jupiter.api.Tag("slow")
public class ChunkedRefreshInterruptTest extends GateTestBase {

    // ---------------------------------------------------------------------
    // (e) refresh interrupted at any chunk boundary leaves the DB consistent
    // ---------------------------------------------------------------------

    private static final class Stop extends RuntimeException {
        Stop() { super("stopped at chunk boundary"); }
    }

    /** A checkpoint (called after each unit, gate released) that stops the run at unit {@code k}. */
    private static Runnable stopAt(int k) {
        int[] n = {0};
        return () -> { if (++n[0] == k) throw new Stop(); };
    }

    private void writeVersion(int files, String salt) throws Exception {
        for (int i = 0; i < files; i++) {
            Path dir = corpus.resolve("d" + (i % 10));
            Files.createDirectories(dir);
            String c = content(i, 20 + (i % 7) * 15, salt);
            Path f = dir.resolve("file_" + i + ".c");
            Files.writeString(f, c);
            // distinct mtime so the mtime pre-filter sees the change
            Files.setLastModifiedTime(f, FileTime.fromMillis(
                1_700_000_000_000L + (salt.hashCode() & 0xffff) * 1000L + i));
            registerVersion(c);
        }
    }

    /** Every file node's chunks match the content its stored hash names; FKs and FTS agree. */
    private void assertConsistent(String source) throws SQLException {
        Database.read(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                try (ResultSet rs = st.executeQuery("PRAGMA foreign_key_check")) {
                    assertFalse(rs.next(), "foreign key violation");
                }
                try (ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
                    rs.next();
                    assertEquals("ok", rs.getString(1));
                }
                try (ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*) FROM nodes_fts WHERE rowid NOT IN (SELECT id FROM nodes)")) {
                    rs.next();
                    assertEquals(0, rs.getLong(1), "nodes_fts row without node");
                }
                try (ResultSet rs = st.executeQuery(
                        "SELECT COUNT(*) FROM nodes n WHERE n.type_id = " + Nodes.TYPE_FILE
                        + " AND n.id NOT IN (SELECT rowid FROM nodes_fts)")) {
                    rs.next();
                    assertEquals(0, rs.getLong(1), "file node without nodes_fts row");
                }
            }
            Projects.Entry p = new Projects(Database.getConnection()).findByName(source);
            if (p == null) return;
            Chunks chunks = new Chunks(Database.getConnection());
            Chunker chunker = new Chunker();
            for (Nodes.Entry n : new Nodes(Database.getConnection()).listFilesByProject(p.id())) {
                String c = crcToContent.get(n.hash());
                assertNotNull(c, "stored hash of " + n.path() + " names a real version");
                assertEquals(chunker.chunk(c).size(), chunks.listByNode(n.id()).size(),
                    "chunks of " + n.path() + " belong to the version its hash names");
            }
        });
    }

    @Test
    void refreshStoppedAtAnyChunkBoundary_leavesDbConsistent_andNextRefreshCompletes() throws Exception {
        int files = 60;
        writeVersion(files, "v1");
        int[] stops = {1, 2, 3, 7, 20, 45, 61, 62, 63};
        for (int k : stops) {
            String src = "s" + k;
            // Fresh index of v1, stopped at unit k.
            try {
                RefreshCommand.refreshOneSource(cli, src, corpus.toString(), null, new MeiliGate(),
                    null, stopAt(k), false, null);
            } catch (Stop expected) { /* stopped */ }
            assertConsistent(src);
            RefreshCommand.refreshOneSource(cli, src, corpus.toString(), null);
            assertConsistent(src);
        }
        // Now change every second file and stop updates at several boundaries.
        for (int i = 0; i < files; i += 2) {
            Path f = corpus.resolve("d" + (i % 10)).resolve("file_" + i + ".c");
            String c = content(i, 90, "v2");
            Files.writeString(f, c);
            Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(1_800_000_000_000L + i));
            registerVersion(c);
        }
        Files.delete(corpus.resolve("d1").resolve("file_1.c"));
        for (int k : stops) {
            String src = "s" + k;
            try {
                RefreshCommand.refreshOneSource(cli, src, null, null, new MeiliGate(),
                    null, stopAt(k), false, null);
            } catch (Stop expected) { /* stopped */ }
            assertConsistent(src);
            RefreshCommand.refreshOneSource(cli, src, null, null);
            assertConsistent(src);
            long nFiles = Database.read(() -> new Nodes(Database.getConnection())
                .countFilesByProject(new Projects(Database.getConnection()).findByName(src).id()));
            assertEquals(files - 1, nFiles, src + " ends with the corpus' files");
        }
    }
}
