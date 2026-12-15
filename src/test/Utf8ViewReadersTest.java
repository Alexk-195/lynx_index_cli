// @file_purpose Ticket 2950: every content reader sees the UTF-8 view of UTF-16/32 and Latin-1 files; the CRC stays on the raw bytes
// @keywords readUtf8 toUtf8 UTF-16 UTF-32 Latin-1 chunk slice read_file_lines grep TextFileReader CRC raw bytes 2950
import lynxindex.*;
import lynxindex.commands.ReindexCommand;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.CRC32;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class Utf8ViewReadersTest extends RefreshTestBase {

    private static final String SRC = "u8v";

    private static byte[] cat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] bom(int... v) {
        byte[] r = new byte[v.length];
        for (int i = 0; i < v.length; i++) r[i] = (byte) v[i];
        return r;
    }

    private static String text() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 120; i++) sb.append("line ").append(i).append(" Größe naïve 中文 value\n");
        return sb.toString();
    }

    private Path wide(String name, String text, Charset cs, byte[] bom) throws Exception {
        Path f = srcDir.resolve(name);
        Files.write(f, cat(bom, text.getBytes(cs)));
        return f;
    }

    // ---- TextFileReader ----

    @Test void readUtf8_validUtf8_returnsSameBytes() throws Exception {
        Path f = writeFile("a.txt", text());
        assertArrayEquals(Files.readAllBytes(f), TextFileReader.readUtf8(f));
    }

    @Test void readUtf8_latin1_isReencoded() throws Exception {
        Path f = srcDir.resolve("l.txt");
        Files.write(f, "café crème\n".getBytes(StandardCharsets.ISO_8859_1));
        assertEquals("café crème\n", new String(TextFileReader.readUtf8(f), StandardCharsets.UTF_8));
    }

    @Test void readUtf8_utf16And32_areReencodedWithoutBom() throws Exception {
        String t = "hello é 中文\n";
        Path le = wide("le.txt", t, StandardCharsets.UTF_16LE, bom(0xFF, 0xFE));
        Path be = wide("be.txt", t, StandardCharsets.UTF_16BE, bom(0xFE, 0xFF));
        Path u32 = wide("u32.txt", t, Charset.forName("UTF-32LE"), bom(0xFF, 0xFE, 0, 0));
        for (Path p : List.of(le, be, u32)) {
            assertEquals(t, new String(TextFileReader.readUtf8(p), StandardCharsets.UTF_8), p.toString());
            assertTrue(TextFileReader.hasWideBom(p), p.toString());
        }
        assertFalse(TextFileReader.hasWideBom(writeFile("plain.txt", t)));
    }

    @Test void readUtf8_utf8Bom_keepsBomBytes() throws Exception {
        Path f = srcDir.resolve("bom.txt");
        byte[] b = cat(bom(0xEF, 0xBB, 0xBF), "abc\n".getBytes(StandardCharsets.UTF_8));
        Files.write(f, b);
        assertArrayEquals(b, TextFileReader.readUtf8(f));
    }

    // ---- chunks of a UTF-16 file slice to the right text ----

    private static String rowText(Chunks.ReindexRow row, ReindexCommand.FileCache cache) throws Exception {
        return ReindexCommand.readChunkContent(row, cache);
    }

    @Test void utf16Refresh_chunksSliceToDecodedText() throws Exception {
        String t = text();
        Path f = wide("w.txt", t, StandardCharsets.UTF_16LE, bom(0xFF, 0xFE));
        String out = run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        assertTrue(out.contains("added=1"), out);
        List<Chunks.ReindexRow> rows = chunks.listForReindexByPath(SRC + "/w.txt");
        assertTrue(rows.size() > 1, "several chunks expected");
        ReindexCommand.FileCache cache = new ReindexCommand.FileCache();
        StringBuilder joined = new StringBuilder();
        String prev = null;
        for (Chunks.ReindexRow row : rows) {
            String c = ReindexCommand.readChunkContent(row, cache);
            assertFalse(c.contains("�"), c);
            assertTrue(t.contains(c), "chunk text must come from the decoded text: " + c);
            joined.append(c);
            prev = c;
        }
        assertNotNull(prev);
        assertTrue(t.startsWith(rowText(rows.get(0), cache)), "first chunk starts the text");
        assertTrue(t.endsWith(prev), "last chunk ends the text");
        // CRC of the node is the CRC of the raw file bytes (UTF-16, with BOM)
        CRC32 crc = new CRC32();
        crc.update(Files.readAllBytes(f));
        assertEquals(crc.getValue(), nodes.findByPath(SRC + "/w.txt").hash());
    }

    @Test void latin1Refresh_chunksSliceToDecodedText() throws Exception {
        String t = text().replace("中文", "xx");
        Path f = srcDir.resolve("l1.txt");
        Files.write(f, t.getBytes(StandardCharsets.ISO_8859_1));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        List<Chunks.ReindexRow> rows = chunks.listForReindexByPath(SRC + "/l1.txt");
        ReindexCommand.FileCache cache = new ReindexCommand.FileCache();
        assertTrue(rows.size() > 1);
        for (Chunks.ReindexRow row : rows) {
            String c = ReindexCommand.readChunkContent(row, cache);
            assertTrue(t.contains(c) && c.contains("Gr\u00F6\u00DFe"), c);
        }
        assertTrue(t.startsWith(ReindexCommand.readChunkContent(rows.get(0), cache)));
        assertTrue(t.endsWith(ReindexCommand.readChunkContent(rows.get(rows.size() - 1), cache)));
    }

    // ---- read_file_lines / grep ----

    @Test void readFile_latin1_returnsDecodedLines() throws Exception {
        Path f = srcDir.resolve("l1.txt");
        Files.write(f, "first café\nsecond line\n".repeat(30).getBytes(StandardCharsets.ISO_8859_1));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        String out = run("read_file_lines", SRC + "/l1.txt", "--max_lines", "2");
        assertTrue(out.contains("first café"), out);
        assertFalse(out.contains("Cannot read file"), out);
        assertTrue(out.contains("of 60"), out);
    }

    @Test void readFileLines_utf16_wholeRangeAndChunk_returnDecodedText() throws Exception {
        wide("w.txt", text(), StandardCharsets.UTF_16LE, bom(0xFF, 0xFE));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        String rf = run("read_file_lines", SRC + "/w.txt", "--max_lines", "3");
        assertTrue(rf.contains("line 0 Größe naïve 中文 value"), rf);
        assertTrue(rf.contains("of 120"), rf);
        String rl = run("read_file_lines", SRC + "/w.txt", "--start_line", "5", "--end_line", "6");
        assertTrue(rl.contains("line 4 Größe") && rl.contains("line 5 Größe"), rl);
        Chunks.Entry first = chunks.listByPath(SRC + "/w.txt").get(0);
        String rc = run("read_file_lines", "--uid", Uid.format(Uid.Kind.CHUNK, first.id()), "--context_lines", "0");
        assertTrue(rc.contains("line 0 Größe"), rc);
    }

    @Test void grep_utf16_findsTextAndIsNotBinary() throws Exception {
        wide("w.txt", text(), StandardCharsets.UTF_16LE, bom(0xFF, 0xFE));
        run("refresh", "--dir", srcDir.toString(), "--source", SRC);
        String fixed = run("grep", "naïve 中文 value", "--source", SRC, "--fixed", "true", "--count", "true");
        assertTrue(fixed.contains("120"), fixed);
        String regex = run("grep", "^line 7 G", "--source", SRC);
        assertTrue(regex.contains("line 7 Gr\u00F6\u00DFe"), regex);
    }
}
