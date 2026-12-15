// @file_purpose Ticket 2720: files skipped on refresh (binary, over the size ceiling) keep a name-only node findable by find_files; no chunks; transitions both ways; verify stays clean
// @keywords skipped skip_reason BINARY TOO_LARGE find_files list_folder read_file_lines refresh max_file_kb name-only node transition verify 2720
import lynxindex.*;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class RefreshSkippedFilesTest extends RefreshTestBase {

    private static final String SRC = "skp";

    private Path writeBinary(String name) throws Exception {
        byte[] b = new byte[2048];
        for (int i = 0; i < b.length; i++) b[i] = (byte) (i % 7 == 0 ? 0 : 'x');
        Path f = srcDir.resolve(name);
        Files.write(f, b);
        return f;
    }

    /** About 600 KB of mostly non-ASCII text: over the 512 KB ceiling. */
    private Path writeHuge(String name) throws Exception {
        String line = "äöüß éè 中文 filler line for the large file\n";
        StringBuilder sb = new StringBuilder();
        while (sb.length() < 600 * 1024) sb.append(line);
        Path f = srcDir.resolve(name);
        Files.writeString(f, sb.toString());
        return f;
    }

    private String skipReason(String nodePath) throws Exception {
        return nodes.skipReason(nodes.findByPath(nodePath).id());
    }

    private int ftsCount(String path) throws Exception {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM nodes_fts WHERE path = '" + path + "'")) {
            return rs.getInt(1);
        }
    }

    @Test
    void skippedFiles_keepNameOnlyNode_noChunks() throws Exception {
        writeFile("good.c", makeLargeContent(2048));
        writeBinary("blob.dat");
        writeHuge("huge_text.txt");

        String out = run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertTrue(out.contains("added=1") && out.contains("skipped=2"), out);

        Nodes.Entry blob = nodes.findByPath(SRC + "/blob.dat");
        Nodes.Entry huge = nodes.findByPath(SRC + "/huge_text.txt");
        assertNotNull(blob, "binary file keeps a node");
        assertNotNull(huge, "oversized file keeps a node");
        assertEquals(Nodes.STATE_SKIPPED, blob.stateId());
        assertEquals(Nodes.STATE_SKIPPED, huge.stateId());
        assertEquals("BINARY", skipReason(SRC + "/blob.dat"));
        assertEquals("TOO_LARGE", skipReason(SRC + "/huge_text.txt"));
        assertNull(blob.hash());
        assertTrue(chunks.listByPath(SRC + "/blob.dat").isEmpty());
        assertTrue(chunks.listByPath(SRC + "/huge_text.txt").isEmpty());
        assertEquals(1, ftsCount(SRC + "/blob.dat"));
        assertEquals(1, ftsCount(SRC + "/huge_text.txt"));
        assertEquals(2, nodes.countSkipped(projects.findByName(SRC).id()));
        // chunk count of the source is only the good file's
        assertEquals(chunks.listByPath(SRC + "/good.c").size(), chunks.count());
    }

    @Test
    void findFiles_returnsSkippedFilesWithReason_listFolderMarksThem() throws Exception {
        writeFile("good.c", makeLargeContent(2048));
        writeBinary("blob.dat");
        writeHuge("huge_text.txt");
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);

        String ff = run("find_files", "blob", "--source", SRC);
        assertTrue(ff.contains(SRC + "/blob.dat"), ff);
        assertTrue(ff.contains("[skipped: BINARY]"), ff);
        String ff2 = run("find_files", "huge_text", "--source", SRC);
        assertTrue(ff2.contains("[skipped: TOO_LARGE]"), ff2);
        String ff3 = run("find_files", "good.c", "--source", SRC);
        assertFalse(ff3.contains("skipped"), ff3);

        // ticket 2760: skipped file has no stored hash but still shows its size
        // ticket 2840: SIZE and HASH are columns; a skipped file keeps its marker and shows HASH -
        run("set_mode", "plain");
        String d1 = run("find_files", "blob", "--source", SRC, "--detailed", "true");
        assertTrue(d1.contains("FILENAME|PATH|SIZE|HASH"), d1);
        assertTrue(d1.matches("(?s).*\\|" + SRC + "/blob\\.dat  \\[skipped: BINARY\\]\\|\\d+B\\|-\\n.*"), d1);
        String d2 = run("find_files", "good.c", "--source", SRC, "--detailed", "true");
        assertTrue(d2.matches("(?s).*\\|" + SRC + "/good\\.c\\|\\d+B\\|[0-9a-f]{8}\\n.*"), d2);
        run("set_mode", "default");

        String lf = run("list_folder", "--source", SRC);
        assertTrue(lf.contains("blob.dat") && lf.contains("[skipped: BINARY]"), lf);

        String rf = run("read_file_lines", SRC + "/blob.dat");
        assertTrue(rf.contains("file not indexed: BINARY"), rf);
        String rl = run("read_file_lines", SRC + "/huge_text.txt", "--start_line", "1", "--end_line", "2");
        assertTrue(rl.contains("file not indexed: TOO_LARGE"), rl);
    }

    @Test
    void secondRefresh_isUnchanged_noFalseUpdate() throws Exception {
        writeFile("good.c", makeLargeContent(2048));
        writeBinary("blob.dat");
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        String out = run("refresh", "--source", SRC);
        assertTrue(out.contains("added=0") && out.contains("updated=0") && out.contains("removed=0"), out);
        assertEquals("BINARY", skipReason(SRC + "/blob.dat"));
    }

    @Test
    void editMakesBinaryIndexable_createsChunks() throws Exception {
        Path f = writeBinary("blob.dat");
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertEquals(Nodes.STATE_SKIPPED, nodes.findByPath(SRC + "/blob.dat").stateId());

        Files.writeString(f, makeLargeContent(3000));
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        String out = run("refresh", "--source", SRC);
        assertTrue(out.contains("updated=1"), out);
        Nodes.Entry n = nodes.findByPath(SRC + "/blob.dat");
        assertEquals(Nodes.STATE_INDEXED, n.stateId());
        assertNull(skipReason(SRC + "/blob.dat"));
        assertFalse(chunks.listByPath(SRC + "/blob.dat").isEmpty());
    }

    @Test
    void raisingMaxFileKb_indexesTheLargeFile_loweringSkipsItAndDropsChunks() throws Exception {
        writeHuge("huge_text.txt");
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertEquals("TOO_LARGE", skipReason(SRC + "/huge_text.txt"));

        run("refresh", "--source", SRC, "--max_file_kb", "0");
        assertEquals(Nodes.STATE_INDEXED, nodes.findByPath(SRC + "/huge_text.txt").stateId());
        assertFalse(chunks.listByPath(SRC + "/huge_text.txt").isEmpty());

        run("refresh", "--source", SRC, "--max_file_kb", "512");
        assertEquals("TOO_LARGE", skipReason(SRC + "/huge_text.txt"));
        assertTrue(chunks.listByPath(SRC + "/huge_text.txt").isEmpty(), "chunks dropped when the file becomes skipped");
        assertEquals(0, chunks.count());
    }

    @Test
    void goodFileTurnsBinary_chunksDropped_nodeKept() throws Exception {
        Path f = writeFile("x.dat", makeLargeContent(3000));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertFalse(chunks.listByPath(SRC + "/x.dat").isEmpty());

        byte[] b = Files.readAllBytes(f);
        b[10] = 0;
        Files.write(f, b);
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        run("refresh", "--source", SRC);
        assertEquals("BINARY", skipReason(SRC + "/x.dat"));
        assertTrue(chunks.listByPath(SRC + "/x.dat").isEmpty());
    }

    @Test
    void deletedSkippedFile_isPruned() throws Exception {
        Path f = writeBinary("blob.dat");
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        Files.delete(f);
        String out = run("refresh", "--source", SRC);
        assertTrue(out.contains("removed=1"), out);
        assertNull(nodes.findByPath(SRC + "/blob.dat"));
        assertEquals(0, ftsCount(SRC + "/blob.dat"));
    }

    private static final byte[] PDF_BYTES = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n%%EOF\n".getBytes();

    @Test
    void refresh_pdfFile_skippedAsBinary() throws Exception {
        Files.write(srcDir.resolve("doc.pdf"), PDF_BYTES);
        writeFile("good.c", makeLargeContent(2048));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertTrue(out.contains("binary=1"), out);
        assertEquals("BINARY", skipReason(SRC + "/doc.pdf"));
        assertTrue(chunks.listByPath(SRC + "/doc.pdf").isEmpty());
    }

    @Test
    void refresh_utf8RussianAndNbspFiles_indexed() throws Exception {
        writeFile("ru.txt", "Привет, мир! Это обычный текст на русском языке.\n".repeat(60));
        writeFile("nbsp.txt", ("\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0\u00A0indented page line\n").repeat(200));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertTrue(out.contains("added=2"), out);
        assertFalse(chunks.listByPath(SRC + "/ru.txt").isEmpty());
        assertFalse(chunks.listByPath(SRC + "/nbsp.txt").isEmpty());
    }

    @Test
    void refresh_utf16BomFile_isIndexed() throws Exception {
        byte[] body = "hello wide world\n".repeat(20).getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
        byte[] b = new byte[body.length + 2];
        b[0] = (byte) 0xFF; b[1] = (byte) 0xFE;
        System.arraycopy(body, 0, b, 2, body.length);
        Files.write(srcDir.resolve("wide.txt"), b);
        String out = run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertTrue(out.contains("added=1"), out);
        assertFalse(out.contains("skipped="), out);
        assertNull(skipReason(SRC + "/wide.txt"));
        assertFalse(chunks.listByPath(SRC + "/wide.txt").isEmpty());
    }

    @Test
    void refresh_indexedFileBecomesPdf_chunksRemoved() throws Exception {
        Path f = writeFile("x.txt", makeLargeContent(3000));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertFalse(chunks.listByPath(SRC + "/x.txt").isEmpty());
        Files.write(f, PDF_BYTES);
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        run("refresh", "--source", SRC);
        assertEquals("BINARY", skipReason(SRC + "/x.txt"));
        assertTrue(chunks.listByPath(SRC + "/x.txt").isEmpty());
        assertEquals(0, chunks.count());
    }

    @Test
    void refresh_unchangedIndexedFile_notReprobed() throws Exception {
        Path f = writeFile("x.txt", makeLargeContent(3000));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        // same size, same mtime, but the content is now a PDF: the stat-only shortcut keeps it indexed
        java.nio.file.attribute.FileTime mt = Files.getLastModifiedTime(f);
        byte[] b = new byte[(int) Files.size(f)];
        java.util.Arrays.fill(b, (byte) 'a');
        System.arraycopy(PDF_BYTES, 0, b, 0, PDF_BYTES.length);
        Files.write(f, b);
        Files.setLastModifiedTime(f, mt);
        run("refresh", "--source", SRC);
        assertEquals(Nodes.STATE_INDEXED, nodes.findByPath(SRC + "/x.txt").stateId());
    }

    @Test
    void indexFile_pdf_rejectedWithReasonAndStoredSkipped() throws Exception {
        Path f = srcDir.resolve("doc.pdf");
        Files.write(f, PDF_BYTES);
        String out = run("index_file", f.toString(), "--source", SRC, "--push", "false");
        assertTrue(out.contains("Not indexed:") && out.contains("PDF signature"), out);
        assertEquals("BINARY", skipReason(SRC + "/doc.pdf"));
        assertTrue(chunks.listByPath(SRC + "/doc.pdf").isEmpty());
    }

    @Test
    void indexFile_lowPrintableRatio_messageShowsPercentage() throws Exception {
        Path f = srcDir.resolve("junk.txt");
        Files.writeString(f, "a".repeat(80) + "\u0007".repeat(20));
        String out = run("index_file", f.toString(), "--source", SRC, "--push", "false");
        assertTrue(out.contains("printable 80.0% < 90%"), out);
    }

    @Test
    void indexFile_formerlyIndexedFileBecomesPdf_chunksRemoved() throws Exception {
        Path f = writeFile("y.txt", makeLargeContent(3000));
        run("index_file", f.toString(), "--source", SRC, "--push", "false");
        assertFalse(chunks.listByPath(SRC + "/y.txt").isEmpty());
        Files.write(f, PDF_BYTES);
        run("index_file", f.toString(), "--source", SRC, "--push", "false");
        assertEquals("BINARY", skipReason(SRC + "/y.txt"));
        assertTrue(chunks.listByPath(SRC + "/y.txt").isEmpty());
    }

    @Test
    void indexFile_utf8Korean_indexed() throws Exception {
        Path f = writeFile("ko.txt", "이것은 한국어 시험 파일입니다.\n".repeat(80));
        String out = run("index_file", f.toString(), "--source", SRC, "--push", "false");
        assertTrue(out.contains("Indexed:"), out);
        assertFalse(chunks.listByPath(SRC + "/ko.txt").isEmpty());
    }

    @Test
    void indexFile_utf16Bom_isIndexed() throws Exception {
        byte[] body = "hello wide world\n".repeat(20).getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
        byte[] b = new byte[body.length + 2];
        b[0] = (byte) 0xFF; b[1] = (byte) 0xFE;
        System.arraycopy(body, 0, b, 2, body.length);
        Path f = srcDir.resolve("wide.txt");
        Files.write(f, b);
        String out = run("index_file", f.toString(), "--source", SRC, "--push", "false");
        assertTrue(out.contains("Indexed:"), out);
        assertNull(skipReason(SRC + "/wide.txt"));
        assertFalse(chunks.listByPath(SRC + "/wide.txt").isEmpty());
    }
}
