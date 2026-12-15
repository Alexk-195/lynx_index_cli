// @file_purpose Tests for FileLines: range clamping and error past the end, head with total count, header and numbering format
// @keywords FileLines Slice range head printHeader printLines truncationNotice rangeClampsTheEnd headOfEmptyFile missingFile ticket 3011
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class FileLinesTest {

    @TempDir Path tempDir;
    private Path file;
    private ByteArrayOutputStream baos;
    private ConsoleOutput console;

    @BeforeEach
    void setUp() throws Exception {
        file = tempDir.resolve("f.txt");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 12; i++) sb.append("l").append(i).append("\n");
        Files.writeString(file, sb.toString());
        baos = new ByteArrayOutputStream();
        console = new ConsoleOutput(new PrintStream(baos), false);
    }

    @Test
    void rangeClampsTheEnd() throws Exception {
        FileLines.Slice s = FileLines.range(file, 10, 99);
        assertEquals(10, s.from());
        assertEquals(12, s.to());
        assertEquals(12, s.total());
        assertEquals(java.util.List.of("l10", "l11", "l12"), s.lines());
    }

    @Test
    void rangePastTheEndIsAnError() {
        FileLines.ReadError e = assertThrows(FileLines.ReadError.class, () -> FileLines.range(file, 13, 20));
        assertEquals("--start_line 13 exceeds file length (12 lines)", e.getMessage());
    }

    @Test
    void missingFile() {
        FileLines.ReadError e = assertThrows(FileLines.ReadError.class, () -> FileLines.range(tempDir.resolve("x"), 1, 2));
        assertTrue(e.getMessage().startsWith("File not found on disk: "));
    }

    @Test
    void headCountsTheWholeFile() throws Exception {
        FileLines.Slice s = FileLines.head(file, 5);
        assertEquals(1, s.from());
        assertEquals(5, s.to());
        assertEquals(12, s.total());
        assertEquals(5, s.lines().size());
        assertEquals(12, FileLines.head(file, 0).to());
        assertEquals(12, FileLines.head(file, 50).to());
    }

    @Test
    void headOfEmptyFile() throws Exception {
        Path empty = tempDir.resolve("e.txt");
        Files.writeString(empty, "");
        FileLines.Slice s = FileLines.head(empty, 0);
        assertEquals(0, s.total());
        assertEquals(0, s.to());
    }

    @Test
    void headerAndNumberingFormat() throws Exception {
        FileLines.Slice s = FileLines.range(file, 9, 12);
        FileLines.printHeader(console, "p/f.txt", "F-X", s, false, false);
        FileLines.printLines(console, s, true);
        assertEquals("path: p/f.txt\nuid: F-X\nlines: 9-12\n\n 9: l9\n10: l10\n11: l11\n12: l12\n", baos.toString());
    }

    @Test
    void headerWithTotalAndTruncation() throws Exception {
        FileLines.Slice s = FileLines.head(file, 3);
        FileLines.printHeader(console, "p/f.txt", null, s, true, true);
        FileLines.printLines(console, s, false);
        assertEquals("path: p/f.txt\nlines: 1-3 of 12 (truncated)\n\nl1\nl2\nl3\n", baos.toString());
        assertEquals("Truncated at 3/12 lines. Raise --max_lines or use start_line/end_line for a specific range.",
            FileLines.truncationNotice(s));
    }

    // ---- ticket 3012: byte-scan reader equals the old whole-list reader ----

    private static byte[] utf16(String text, boolean bigEndian) {
        byte[] body = text.getBytes(bigEndian ? java.nio.charset.StandardCharsets.UTF_16BE : java.nio.charset.StandardCharsets.UTF_16LE);
        byte[] out = new byte[body.length + 2];
        out[0] = (byte) (bigEndian ? 0xFE : 0xFF);
        out[1] = (byte) (bigEndian ? 0xFF : 0xFE);
        System.arraycopy(body, 0, out, 2, body.length);
        return out;
    }

    private void assertSameAsOldReader(String name, byte[] content) throws Exception {
        Path f = tempDir.resolve("fx_" + name);
        Files.write(f, content);
        java.util.List<String> old = TextFileReader.readAllLinesUtf8(f);
        int total = old.size();
        FileLines.Slice h = FileLines.head(f, 0);
        assertEquals(total, h.total(), name + " total");
        assertEquals(old, h.lines(), name + " head(0)");
        assertEquals(total, h.to(), name + " head(0).to");
        FileLines.Slice h2 = FileLines.head(f, 2);
        assertEquals(total, h2.total(), name + " head(2) total");
        assertEquals(old.subList(0, Math.min(2, total)), h2.lines(), name + " head(2)");
        if (total == 0) return;
        int[][] ranges = {{1, 1}, {1, total}, {total, total}, {Math.max(1, total / 2), Math.min(total, total / 2 + 1)}, {1, total + 50}};
        for (int[] r : ranges) {
            FileLines.Slice s = FileLines.range(f, r[0], r[1]);
            int end = Math.min(r[1], total);
            assertEquals(old.subList(r[0] - 1, end), s.lines(), name + " range " + r[0] + "-" + r[1]);
            assertEquals(total, s.total(), name + " range total");
            assertEquals(end, s.to(), name + " range to");
        }
        assertThrows(FileLines.ReadError.class, () -> FileLines.range(f, total + 1, total + 2), name + " past end");
    }

    @Test
    void byteScanMatchesOldReaderOnAllFixtures() throws Exception {
        java.nio.charset.Charset u8 = java.nio.charset.StandardCharsets.UTF_8;
        assertSameAsOldReader("lf", "a\nb\nc\n".getBytes(u8));
        assertSameAsOldReader("crlf", "a\r\nb\r\nc\r\n".getBytes(u8));
        assertSameAsOldReader("cr", "a\rb\rc\r".getBytes(u8));
        assertSameAsOldReader("mixed", "a\nb\r\nc\rd\n\re".getBytes(u8));
        assertSameAsOldReader("empty", new byte[0]);
        assertSameAsOldReader("single", "only".getBytes(u8));
        assertSameAsOldReader("trailing", "a\nb\n".getBytes(u8));
        assertSameAsOldReader("blank_end", "a\nb\n\n\n".getBytes(u8));
        assertSameAsOldReader("only_newline", "\n".getBytes(u8));
        assertSameAsOldReader("crlf_only", "\r\n\r\n".getBytes(u8));
        assertSameAsOldReader("bom", ("\uFEFFfirst\nsecond\n").getBytes(u8));
        assertSameAsOldReader("latin1", new byte[] {'c', 'a', 'f', (byte) 0xE9, '\n', (byte) 0xFC, 'b', 'e', 'r', '\r', 'x'});
        assertSameAsOldReader("utf16le", utf16("h\u00e9llo\nw\u00f6rld\r\nz", false));
        assertSameAsOldReader("utf16be", utf16("h\u00e9llo\nw\u00f6rld\r\nz", true));
        assertSameAsOldReader("multibyte", "\u00e4\u00f6\u00fc \u20ac\n\u65e5\u672c\u8a9e\r\n\ud83d\ude00 end\n".getBytes(u8));
    }

    @Test
    void bomIsKeptAsFeff() throws Exception {
        Path f = tempDir.resolve("bom.txt");
        Files.write(f, "\uFEFFfirst\nsecond\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(TextFileReader.readAllLinesUtf8(f).get(0), FileLines.range(f, 1, 1).lines().get(0));
    }

    @Test
    void generated20MbFileHead() throws Exception {
        Path f = tempDir.resolve("big.txt");
        try (java.io.BufferedWriter w = Files.newBufferedWriter(f)) {
            for (int i = 1; i <= 400_000; i++) w.write("line number " + i + " with some padding text to reach size\n");
        }
        assertTrue(Files.size(f) > 18_000_000L);
        FileLines.Slice s = FileLines.head(f, 500);
        assertEquals(500, s.lines().size());
        assertEquals(400_000, s.total());
        assertEquals("line number 500 with some padding text to reach size", s.lines().get(499));
    }
}
