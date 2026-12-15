// @file_purpose Integration tests for UID output and the uid parameter of find_files, recent, list_folder, read_file_lines, outline and read_element
// @keywords UID F- C- uid parameter plain number auto resolve Hint first line file UID read_file_lines error invalid UID unknown id refresh hint
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class UidCommandsTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private long fileId;
    private long chunkId;
    private String fileUid;
    private String chunkUid;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));

        Path f = tempDir.resolve("widget.txt");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 40; i++) sb.append("line ").append(i).append("\n");
        Files.writeString(f, sb.toString());
        run("index_file", f.toString(), "--source", "proj");

        Nodes.Entry node = new Nodes(Database.getConnection()).findByPath("proj/widget.txt");
        assertNotNull(node);
        fileId = node.id();
        List<Chunks.Entry> chunks = new Chunks(Database.getConnection()).listByPath("proj/widget.txt");
        chunkId = chunks.get(0).id();
        fileUid = Uid.format(Uid.Kind.FILE, fileId);
        chunkUid = Uid.format(Uid.Kind.CHUNK, chunkId);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static String firstLine(String out) {
        return out.stripLeading().lines().findFirst().orElse("");
    }

    // ---- output ----

    @Test
    void findFiles_printsFileUid_notNumericId() {
        String out = run("find_files", "widget");
        assertTrue(out.contains("UID"), out);
        assertTrue(out.contains(fileUid), out);
        assertTrue(out.contains("proj/widget.txt"), out);
    }

    @Test
    void recent_printsFileUid() {
        String out = run("recent", "--source", "proj");
        assertTrue(out.contains("UID") && out.contains(fileUid), out);
    }

    @Test
    void listFolder_printsUidsOfFolderAndFile() {
        String out = run("list_folder", "--source", "proj");
        assertTrue(out.contains(fileUid), out);
        Nodes.Entry root;
        try {
            root = new Nodes(Database.getConnection()).findById(
                new Projects(Database.getConnection()).findByName("proj").rootNodeId());
        } catch (Exception e) { throw new AssertionError(e); }
        assertTrue(out.contains(Uid.format(Uid.Kind.FILE, root.id())), "folder UID in the header: " + out);
    }

    @Test
    void listFolder_byUid_ofFolder() throws Exception {
        long rootId = new Projects(Database.getConnection()).findByName("proj").rootNodeId();
        String out = run("list_folder", "--uid", Uid.format(Uid.Kind.FILE, rootId));
        assertTrue(out.contains("proj/widget.txt") && out.contains(fileUid), out);
    }

    @Test
    void readHeaders_showUid() {
        String file = run("read_file_lines", "proj/widget.txt");
        assertTrue(file.contains("path: proj/widget.txt") && file.contains("uid: " + fileUid), file);
        String lines = run("read_file_lines", "proj/widget.txt", "--start_line", "2", "--end_line", "3");
        assertTrue(lines.contains("uid: " + fileUid), lines);
        String chunk = run("read_file_lines", "--uid", chunkUid);
        assertTrue(chunk.contains("uid: " + chunkUid + " (file " + fileUid + ")"), chunk);
    }

    // ---- input: read_file_lines ----

    @Test
    void readFileLines_byFileUid_lowerCase_plainNumberRejected() {
        String byUid = run("read_file_lines", "--uid", fileUid);
        assertTrue(byUid.contains("path: proj/widget.txt") && byUid.contains("line 40"), byUid);
        assertFalse(byUid.contains("Hint:"), byUid);
        assertTrue(run("read_file_lines", "--uid", fileUid.toLowerCase()).contains("line 40"));
        String plain = run("read_file_lines", "--uid", String.valueOf(fileId));
        assertTrue(plain.contains("is a plain number: give a UID with its prefix, " + fileUid), plain);
    }

    @Test
    void readFileLines_byUid_range() {
        String out = run("read_file_lines", "--uid", fileUid, "--start_line", "5", "--end_line", "6");
        assertTrue(out.contains("5: line 5") && out.contains("6: line 6"), out);
    }

    @Test
    void outline_chunkUid_resolvesToFile_hintIsFirstLine() {
        String out = run("read_outline", "--uid", chunkUid);
        assertEquals("Hint: " + chunkUid + " is a chunk; showing its file " + fileUid
            + ". Use read_file_lines(uid=" + chunkUid + ") for the chunk with context.", firstLine(out));
        assertTrue(out.contains("proj/widget.txt"), out);
    }

    @Test
    void readFileLines_chunkWithRange_andList_chunkUid_hintFirst() {
        String out = run("read_file_lines", "--uid", chunkUid, "--start_line", "1", "--end_line", "2");
        assertTrue(firstLine(out).startsWith("Hint: " + chunkUid + " is a chunk of " + fileUid), out);
        String list = run("list_folder", "--uid", chunkUid);
        assertEquals("Hint: " + chunkUid + " is a chunk of file " + fileUid + "; showing its folder " + rootUid()
            + ". Use read_file_lines(uid=" + chunkUid + ") to read the chunk.", firstLine(list), list);
    }

    private String rootUid() {
        try {
            Nodes.Entry n = new Nodes(Database.getConnection()).findById(fileId);
            Long parent = n.parentId() != null ? n.parentId()
                : new Projects(Database.getConnection()).findByName("proj").rootNodeId();
            return Uid.format(Uid.Kind.FILE, parent);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void listFolder_onFile_listsParentFolderWithHint_rootLevelFile() {
        String expect = "Hint: " + fileUid + " is a file; showing its folder " + rootUid()
            + ". Use read_file_lines(uid=" + fileUid + ") to read it.";
        String byUid = run("list_folder", "--uid", fileUid);
        assertEquals(expect, firstLine(byUid), byUid);
        assertTrue(byUid.contains("proj/widget.txt  [file]  " + fileUid), byUid);
        String byPath = run("list_folder", "proj/widget.txt");
        assertEquals(expect, firstLine(byPath), byPath);
        assertTrue(byPath.contains("proj/widget.txt  [file]  " + fileUid), byPath);
        assertFalse(byPath.contains("no children"), byPath);
    }

    @Test
    void readElement_folderAndUidAsName_areErrors() {
        String folder = rootUid();
        String byUid = run("read_element", "Nothing", "--uid", folder);
        assertTrue(byUid.contains(folder + " is a folder (") && byUid.contains("): read_element needs a file in path or uid; use source=... or search_by_element"), byUid);
        String byPath = run("read_element", "Nothing", "--path", "proj");
        assertTrue(byPath.contains(" is a folder (proj): read_element needs a file"), byPath);
        String chunk = run("read_element", chunkUid);
        assertTrue(chunk.contains(chunkUid + " is a chunk UID, not an element name: use read_file_lines(uid=" + chunkUid
            + "), or read_outline(uid=" + chunkUid + ") to see its file's elements"), chunk);
        String file = run("read_element", fileUid);
        assertTrue(file.contains(fileUid + " is a file UID, not an element name: use read_outline(uid=" + fileUid
            + ") or read_file_lines(uid=" + fileUid + ")"), file);
        assertTrue(run("read_element", "Nothing", "--uid", fileUid).contains("no element named Nothing"));
    }

    @Test
    void outline_onFolder_showsListingWithHint() {
        String folder = rootUid();
        String expect = "Hint: " + folder + " is a folder; showing its entries. Use read_outline(uid=...) with a file UID below, or list_folder(uid="
            + folder + ", depth=2).";
        String byUid = run("read_outline", "--uid", folder);
        assertEquals(expect, firstLine(byUid), byUid);
        assertTrue(byUid.contains("proj/widget.txt  [file]  " + fileUid), byUid);
        String byPath = run("read_outline", "proj");
        assertEquals(expect, firstLine(byPath), byPath);
    }

    @Test
    void outline_andReadElement_acceptUid() {
        String out = run("read_outline", "--uid", chunkUid);
        assertTrue(firstLine(out).startsWith("Hint: " + chunkUid + " is a chunk"), out);
        assertTrue(out.contains("no elements in proj/widget.txt"), out);
        String ok = run("read_outline", "--uid", fileUid);
        assertTrue(ok.contains("no elements in proj/widget.txt") && !ok.contains("Hint:"), ok);
        String el = run("read_element", "Nothing", "--uid", fileUid);
        assertFalse(el.contains("Invalid UID") || el.contains("invalid UID"), el);
        String both = run("read_element", "Nothing", "--uid", fileUid, "--path", "proj/widget.txt");
        assertTrue(both.contains("either path or uid"), both);
    }

    @Test
    void pathAndUid_neitherOrBoth_isAnError() {
        assertTrue(run("read_file_lines", "proj/widget.txt", "--uid", fileUid).contains("either path or uid"));
        assertTrue(run("read_file_lines").contains("Give path"), "neither");
        assertTrue(run("read_outline", "proj/widget.txt", "--uid", fileUid).contains("either path or uid"));
    }

    @Test
    void unknownPath_isNeverReadAsFileUidWithoutPrefix() {
        String out = run("read_file_lines", fileUid.substring(2));   // payload without prefix: not an indexed path
        assertTrue(out.contains("Unknown path") || out.contains("plain number"), out);
    }

    @Test
    void readFileLines_chunkByUid_andLowerCase() {
        assertTrue(run("read_file_lines", "--uid", chunkUid).contains("line 1"));
        assertTrue(run("read_file_lines", "--uid", chunkUid.toLowerCase(), "--context_lines", "0").contains("line 1"));
        assertTrue(run("read_file_lines", chunkUid).contains("line 1"), "a prefixed UID given as path is used as uid");
    }

    @Test
    void readFileLines_fileUid_returnsWholeFile_sameLinesAsPath() {
        String byUid = run("read_file_lines", "--uid", fileUid);
        String byPath = run("read_file_lines", "proj/widget.txt");
        assertEquals(byPath.strip(), byUid.strip());
        assertFalse(byUid.contains("Hint:"), byUid);
    }

    @Test
    void readFileLines_chunkUid_honoursContext() throws Exception {
        Chunks chunks = new Chunks(Database.getConnection());
        for (Chunks.Entry e : chunks.listByNode(fileId)) {
            try (var st = Database.getConnection().createStatement()) {
                st.executeUpdate("DELETE FROM chunks WHERE id = " + e.id());
            }
        }
        Chunks.Entry low = chunks.add(fileId, 0, 100, 10, 12, false);
        String lowUid = Uid.format(Uid.Kind.CHUNK, low.id());
        String out = run("read_file_lines", "--uid", lowUid, "--context_lines", "0");
        assertTrue(out.contains("lines: 10-12"), out);
        assertTrue(out.contains("line 10") && !out.contains("line 13"), out);
        String ctx = run("read_file_lines", "--uid", lowUid, "--context_lines", "2");
        assertTrue(ctx.contains("lines: 8-14"), ctx);
    }

    @Test
    void readFileLines_fileUidWithoutChunks_stillReadsTheFile() throws Exception {
        try (var st = Database.getConnection().createStatement()) {
            st.executeUpdate("DELETE FROM chunks WHERE file_id = " + fileId);
        }
        String out = run("read_file_lines", "--uid", fileUid);
        assertTrue(out.contains("line 40"), out);
        assertFalse(out.contains("Hint:"), out);
    }

    @Test
    void readFileLines_unknownFileUid_isNotFound() {
        String out = run("read_file_lines", "--uid", Uid.format(Uid.Kind.FILE, fileId + 100000));
        assertTrue(out.contains("Unknown file UID") && out.contains("background refresh"), out);
    }

    // ---- errors ----

    @Test
    void decodeErrors_areRejectedWithShape() {
        String typo = chunkUid.substring(0, chunkUid.length() - 1) + (chunkUid.endsWith("0") ? "1" : "0");
        for (String bad : new String[] {typo, "C-", "C-12U45", "X-1A2B3", "E-1A2B3", "banana"}) {
            String out = run("read_file_lines", "--uid", bad);
            assertTrue(out.contains("invalid UID (probable typo)"), bad + " -> " + out);
            assertTrue(out.contains("Expected shape"), out);
            assertFalse(out.contains("line 1"), out);
        }
        assertTrue(run("read_file_lines", "--uid", "F-12U45").contains("invalid UID (probable typo)"));
    }

    @Test
    void unknownId_saysRefreshAndSearchAgain() {
        String chunk = run("read_file_lines", "--uid", Uid.format(Uid.Kind.CHUNK, chunkId + 100000));
        assertTrue(chunk.contains("Unknown chunk UID") && chunk.contains("background refresh") && chunk.contains("Search again"), chunk);
        String file = run("read_file_lines", "--uid", Uid.format(Uid.Kind.FILE, fileId + 100000));
        assertTrue(file.contains("Unknown file UID") && file.contains("background refresh"), file);
    }
}
