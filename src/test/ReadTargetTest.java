// @file_purpose Tests for ReadTarget.resolve: file by path and UID, chunk UID, folder, skipped, unknown and error cases
// @keywords ReadTarget resolve chunkUid hint folder skipped unknown missingProjectRow UidError ticket 3011
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class ReadTargetTest {

    @TempDir Path tempDir;
    private Path srcDir;
    private LynxIndexCLI cli;
    private Connection conn;
    private Nodes.Entry file;
    private Nodes.Entry folder;
    private Chunks.Entry chunk;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectories(srcDir.resolve("sub"));
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 20; i++) sb.append("line ").append(i).append("\n");
        Files.writeString(srcDir.resolve("sub/a.c"), sb.toString());
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false));
        cli.initializeArgs(new String[] {"refresh", "--dir", srcDir.toString(), "--source", "proj"});
        cli.runNonInteractive();
        Nodes nodes = new Nodes(conn);
        file = nodes.findByPath("proj/sub/a.c");
        folder = nodes.findByPath("proj/sub");
        assertNotNull(file);
        assertNotNull(folder);
        chunk = new Chunks(conn).listByNode(file.id()).get(0);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String err(String path, String uid, ReadTarget.Want want) throws Exception {
        try {
            ReadTarget.resolve(conn, path, uid, want);
        } catch (UidResolver.UidError e) {
            return e.getMessage();
        }
        return fail("expected UidError");
    }

    @Test
    void fileByPath() throws Exception {
        ReadTarget.Resolved r = ReadTarget.resolve(conn, "proj/sub/a.c", null, ReadTarget.Want.FILE);
        assertEquals(file.id(), r.node().id());
        assertEquals("proj", r.project().name());
        assertNull(r.hint());
        assertEquals(srcDir.resolve("sub/a.c"), r.diskPath());
    }

    @Test
    void fileByUidAndPlainNumber() throws Exception {
        assertEquals(file.id(), ReadTarget.resolve(conn, null, Uid.format(Uid.Kind.FILE, file.id()),
            ReadTarget.Want.FILE).node().id());
        assertEquals(file.id(), ReadTarget.resolve(conn, null, String.valueOf(file.id()),
            ReadTarget.Want.FILE).node().id());
    }

    @Test
    void chunkUidGivesHintForFileWant() throws Exception {
        ReadTarget.Resolved r = ReadTarget.resolve(conn, null, Uid.format(Uid.Kind.CHUNK, chunk.id()),
            ReadTarget.Want.FILE);
        assertEquals(file.id(), r.node().id());
        assertTrue(r.hint().startsWith("Hint: " + Uid.format(Uid.Kind.CHUNK, chunk.id()) + " is a chunk; showing its file"), r.hint());
    }

    @Test
    void chunkWantReturnsChunk() throws Exception {
        ReadTarget.Resolved r = ReadTarget.resolve(conn, null, Uid.format(Uid.Kind.CHUNK, chunk.id()),
            ReadTarget.Want.CHUNK);
        assertEquals(chunk.id(), r.chunk().id());
        assertEquals(file.id(), r.node().id());
        assertNull(r.hint());
    }

    @Test
    void folderIsErrorForFileAndNodeForNode() throws Exception {
        assertEquals("Unknown or not-indexed path: proj/sub", err("proj/sub", null, ReadTarget.Want.FILE));
        assertEquals("Unknown or not-indexed path: proj/sub",
            err(null, Uid.format(Uid.Kind.FILE, folder.id()), ReadTarget.Want.FILE));
        assertEquals(folder.id(), ReadTarget.resolve(conn, "proj/sub", null, ReadTarget.Want.NODE).node().id());
    }

    @Test
    void unknownPath() throws Exception {
        assertEquals("Unknown or not-indexed path: proj/nope.c", err("proj/nope.c", null, ReadTarget.Want.FILE));
        assertNull(ReadTarget.resolve(conn, "proj/nope.c", null, ReadTarget.Want.NODE).node());
    }

    @Test
    void skippedFile() throws Exception {
        new Nodes(conn).setSkipped(file.id(), "too big");
        String m = err("proj/sub/a.c", null, ReadTarget.Want.FILE);
        assertTrue(m.startsWith("file not indexed: too big (proj/sub/a.c is known by name only;"), m);
    }

    @Test
    void unknownUid() throws Exception {
        assertTrue(err(null, Uid.format(Uid.Kind.FILE, 99999), ReadTarget.Want.FILE).startsWith("Unknown file UID"));
        assertTrue(err(null, Uid.format(Uid.Kind.CHUNK, 99999), ReadTarget.Want.CHUNK).startsWith("Unknown chunk UID"));
    }

    @Test
    void pathAndUidBothOrNeither() throws Exception {
        assertEquals("Give either path or uid, not both.", err("proj/sub/a.c", "F-1", ReadTarget.Want.FILE));
        assertTrue(err(null, null, ReadTarget.Want.FILE).startsWith("Give path"));
    }

    @Test
    void missingProjectRow() throws Exception {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys=OFF");
            st.execute("DELETE FROM projects");
        }
        String m = err("proj/sub/a.c", null, ReadTarget.Want.FILE);
        assertTrue(m.contains("is missing from the index"), m);
    }
}
