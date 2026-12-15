// @file_purpose Ticket 3030: the file UID (F-...) in grep rows and in search hits equals the find_files UID, is identical with index=true and index=false, and works as uid in read_file_lines and outline
// @keywords GrepFileUidTest grep search FILE_UID file UID F- find_files index true false read_file_lines outline read_element ticket 3030
import lynxindex.*;
import lynxindex.commands.SearchCommand;
import org.junit.jupiter.api.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@Tag("slow")
public class GrepFileUidTest extends RefreshTestBase {

    @BeforeEach
    void corpus() throws Exception {
        writeNestedFile("a/one.c", "int needle_uid_x(void)\n{\n\treturn 1;\n}\nint other;\n");
        writeNestedFile("b/two.c", "static int needle_uid_x(int a)\n{\n\treturn a + needle_uid_x(2);\n}\n");
        writeNestedFile("c/three.txt", "needle_uid_x in text\n");
        run("refresh", "--dir", srcDir.toString(), "--source", "gu");
    }

    /** Rows of a table output: cells of every line that starts with a UID cell. */
    private static List<String[]> rows(String out) {
        List<String[]> rows = new ArrayList<>();
        for (String l : out.split("\n")) {
            if (!l.startsWith("|")) continue;
            String[] cells = Arrays.stream(l.substring(1).split("\\|")).map(String::trim).toArray(String[]::new);
            if (cells.length > 1 && cells[0].matches("F-\\w+|-|C-\\w+")) rows.add(cells);
        }
        return rows;
    }

    private String fileUid(String path) throws Exception {
        return Uid.format(Uid.Kind.FILE, nodes.findByPath(path).id());
    }

    /** The UID column of find_files for the path. */
    private String findFilesUid(String name, String path) {
        for (String[] r : rows(run("find_files", name))) if (r[2].equals(path)) return r[0];
        return fail("find_files did not return " + path);
    }

    @Test
    void grepRowsStartWithTheFindFilesUidAndAreTheSameWithAndWithoutIndex() throws Exception {
        String off = run("grep", "needle_uid_x", "--fixed", "true", "--index", "false");
        String on = run("grep", "needle_uid_x", "--fixed", "true", "--index", "true");
        assertEquals(off, on, "index=true and index=false give the same rows including UIDs");
        assertTrue(off.contains("UID") && off.indexOf("UID") < off.indexOf("PATH"), off);
        List<String[]> rows = rows(off);
        assertEquals(4, rows.size(), off);
        for (String[] r : rows) {
            assertEquals(fileUid(r[1]), r[0], "row " + Arrays.toString(r));
            assertEquals(findFilesUid(Path.of(r[1]).getFileName().toString(), r[1]), r[0], "same UID as find_files");
        }
    }

    @Test
    void grepUidWorksInReadFileLinesAndOutline() throws Exception {
        String[] row = rows(run("grep", "needle_uid_x", "--fixed", "true", "--source", "gu", "--ext", ".c")).get(0);
        String read = run("read_file_lines", "--uid", row[0], "--start_line", "1", "--end_line", "2");
        assertTrue(read.contains("path: " + row[1]) && read.contains("uid: " + row[0]), read);
        String outline = run("outline", "--uid", row[0]);
        assertTrue(outline.startsWith("path: " + row[1] + "\nuid: " + row[0] + "\n"), outline);
    }

    @Test
    void grepCountAndNoMatchStayWithoutUid() {
        String count = run("grep", "needle_uid_x", "--fixed", "true", "--count", "true");
        assertFalse(count.contains("UID"), count);
        String none = run("grep", "no_such_thing_zz", "--fixed", "true");
        assertTrue(none.contains("No matches for"), none);
    }

    @Test
    void searchHitsCarryTheFileUidNextToTheChunkUid() throws Exception {
        long fileId = nodes.findByPath("gu/a/one.c").id();
        long chunk;
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM chunks WHERE file_id = ? LIMIT 1")) {
            ps.setLong(1, fileId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "refresh made a chunk");
                chunk = rs.getLong(1);
            }
        }
        List<MeiliClient.SearchHit> hits = List.of(new MeiliClient.SearchHit(chunk, "gu", "gu/a/one.c", 1, 5, "code", "snip", "snip"));
        Map<Long, String> uids = SearchCommand.fileUids(hits);
        assertEquals(Uid.format(Uid.Kind.FILE, fileId), uids.get(chunk));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        SearchCommand.printResults(new ConsoleOutput(new PrintStream(bos), false), hits, true, null, Map.of(), uids, null);
        String out = bos.toString();
        assertTrue(out.indexOf("| UID") >= 0 && out.indexOf("FILE_UID") > out.indexOf("UID"), out);
        String[] r = rows(out).get(0);
        assertEquals(Uid.format(Uid.Kind.CHUNK, chunk), r[0]);
        assertEquals(findFilesUid("one.c", "gu/a/one.c"), r[1], "FILE_UID equals the find_files UID");
        assertEquals("gu/a/one.c", r[2]);
    }

    @Test
    void searchHitOfAMissingChunkShowsDash() {
        List<MeiliClient.SearchHit> hits = List.of(new MeiliClient.SearchHit(999999, "gu", "gu/x.c", 1, 5, "code", "s", "s"));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        SearchCommand.printResults(new ConsoleOutput(new PrintStream(bos), false), hits, true, null, Map.of(), SearchCommand.fileUids(hits), null);
        assertEquals("-", rows(bos.toString()).get(0)[1]);
    }
}
