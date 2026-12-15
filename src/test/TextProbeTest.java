// @file_purpose Ticket 2930: unit tests for TextProbe rule R7 (signature, NUL, printable ratio >= 0.90) and the shared charset detection with TextFileReader
// @keywords TextProbe probe text binary signature PDF NUL printable ratio 0.90 BOM UTF-16 UTF-32 Latin-1 NBSP Russian CJK decode detect
import lynxindex.CorpusFilter;
import lynxindex.TextFileReader;
import lynxindex.TextProbe;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

public class TextProbeTest {

    private static TextProbe.Verdict probe(byte[] b) {
        int len = Math.min(b.length, CorpusFilter.BINARY_PROBE_BYTES);
        return TextProbe.probe(b, len, b.length > CorpusFilter.BINARY_PROBE_BYTES);
    }

    private static TextProbe.Verdict probe(String s) { return probe(s.getBytes(StandardCharsets.UTF_8)); }

    private static byte[] cat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] r = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, r, o, p.length); o += p.length; }
        return r;
    }

    private static byte[] bytes(int... v) {
        byte[] r = new byte[v.length];
        for (int i = 0; i < v.length; i++) r[i] = (byte) v[i];
        return r;
    }

    private static String repeat(String s, int n) { return s.repeat(n); }

    @Test void probe_emptyFile_isText() { assertTrue(probe(new byte[0]).text()); }

    @Test void probe_bomOnlyFile_isText() {
        assertTrue(probe(bytes(0xFF, 0xFE)).text());
        assertTrue(probe(bytes(0xEF, 0xBB, 0xBF)).text());
    }

    @Test void probe_plainAscii_isText() { assertTrue(probe("int main() { return 0; }\n").text()); }

    @Test void probe_utf8Russian_isText() { assertTrue(probe(repeat("Привет, мир! Это обычный текст.\n", 50)).text()); }
    @Test void probe_utf8Greek_isText() { assertTrue(probe(repeat("Γειά σου Κόσμε\n", 50)).text()); }
    @Test void probe_utf8Chinese_isText() { assertTrue(probe(repeat("这是一个中文测试文件。\n", 80)).text()); }
    @Test void probe_utf8Japanese_isText() { assertTrue(probe(repeat("これは日本語のテストです。\n", 80)).text()); }
    @Test void probe_utf8Korean_isText() { assertTrue(probe(repeat("이것은 한국어 시험 파일입니다.\n", 80)).text()); }
    @Test void probe_utf8Arabic_isText() { assertTrue(probe(repeat("مرحبا بالعالم هذا اختبار\n", 50)).text()); }
    @Test void probe_utf8PersianWithZwnj_isText() { assertTrue(probe(repeat("می‌خواهم نمی‌دانم\n", 80)).text()); }
    @Test void probe_utf8EmojiZwj_isText() { assertTrue(probe(repeat("👨‍👩‍👧 text\n", 80)).text()); }

    @Test void probe_utf8WithNbspIndentation_isText() {
        String line = "        Indented page line\n";
        TextProbe.Verdict v = probe(repeat(line, 300));
        assertTrue(v.text(), v.describe());
        assertEquals(1.0, v.printableRatio(), 1e-9);
    }

    @Test void probe_utf8WithBom_isText() {
        byte[] b = cat(bytes(0xEF, 0xBB, 0xBF), "hello\n".getBytes(StandardCharsets.UTF_8));
        TextProbe.Verdict v = probe(b);
        assertTrue(v.text());
        assertEquals(StandardCharsets.UTF_8, v.charset());
    }

    @Test void probe_utf16LeWithBom_isText() {
        byte[] b = cat(bytes(0xFF, 0xFE), "hello world\n".getBytes(StandardCharsets.UTF_16LE));
        TextProbe.Verdict v = probe(b);
        assertTrue(v.text(), v.describe());
        assertTrue(TextFileReader.isWideCharset(v.charset()));
    }

    @Test void probe_utf16BeWithBom_isText() {
        byte[] b = cat(bytes(0xFE, 0xFF), "hello world\n".getBytes(StandardCharsets.UTF_16BE));
        TextProbe.Verdict v = probe(b);
        assertTrue(v.text(), v.describe());
        assertTrue(TextFileReader.isWideCharset(v.charset()));
    }

    @Test void probe_utf32LeWithBom_isText() {
        byte[] b = cat(bytes(0xFF, 0xFE, 0, 0), "hello world\n".getBytes(Charset.forName("UTF-32LE")));
        TextProbe.Verdict v = probe(b);
        assertTrue(v.text(), v.describe());
        assertTrue(TextFileReader.isWideCharset(v.charset()));
    }

    @Test void probe_utf16WithoutBom_isBinary() {
        TextProbe.Verdict v = probe("hello world\n".getBytes(StandardCharsets.UTF_16LE));
        assertFalse(v.text());
        assertEquals("NUL character", v.reason());
    }

    @Test void probe_latin1German_isText() {
        TextProbe.Verdict v = probe("Größe, Übung, Straße, Äpfel\n".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(v.text());
        assertEquals(StandardCharsets.ISO_8859_1, v.charset());
    }

    @Test void probe_latin1French_isText() {
        assertTrue(probe("Voilà un été très français, où l'âme\n".getBytes(StandardCharsets.ISO_8859_1)).text());
    }

    @Test void probe_multibyteCharCutAtProbeEnd_isText() {
        // CJK body of 3-byte characters; the 8192-byte window cuts one character in half.
        StringBuilder sb = new StringBuilder("a");
        while (sb.toString().getBytes(StandardCharsets.UTF_8).length < 9000) sb.append("中");
        byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
        assertNotEquals(0, (8192 - 1) % 3, "fixture must cut a character");
        TextProbe.Verdict v = probe(b);
        assertTrue(v.text(), v.describe());
        assertEquals(StandardCharsets.UTF_8, v.charset());
        assertEquals(1.0, v.printableRatio(), 1e-9);
    }

    @Test void probe_utf16OddByteAtProbeEnd_isText() {
        byte[] body = repeat("text line\n", 1000).getBytes(StandardCharsets.UTF_16LE);
        byte[] b = cat(bytes(0xFF, 0xFE), body);
        // sample = 8192 bytes = BOM + 8190 bytes -> even body; cut one byte to make it odd
        TextProbe.Verdict v = TextProbe.probe(b, 8191, true);
        assertTrue(v.text(), v.describe());
        assertEquals(0, v.nonPrintable());
    }

    @Test void probe_minimalPdfWithoutNul_isBinary() {
        TextProbe.Verdict v = probe("%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n%%EOF\n");
        assertFalse(v.text());
        assertEquals("PDF signature", v.reason());
    }

    @Test void probe_asciiOnlyPdf_isBinary() {
        assertFalse(probe("%PDF-1.7\n" + repeat("0 0 m 10 10 l S\n", 400)).text());
    }

    @Test void probe_pdfHeaderAfterJunk_isBinary() {
        assertFalse(probe("junk before the header\n%PDF-1.3\nbody\n").text());
    }

    @Test void probe_pdfHeaderBeyondWindow_isText() {
        assertTrue(probe(repeat("x", 1100) + "\n%PDF-1.3\n").text());
    }

    @Test void probe_textQuotingPdfMarker_isText() {
        assertTrue(probe("Notes: the marker %PDF- alone, then words.\nMore text here.\n").text());
    }

    @Test void probe_pngSignature_isBinary() {
        assertFalse(probe(cat(bytes(0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'), "IHDR".getBytes())).text());
    }

    @Test void probe_zipSignature_isBinary() {
        assertFalse(probe(cat(bytes('P', 'K', 3, 4), "abcdefgh".getBytes())).text());
    }

    @Test void probe_classSignature_isBinary() {
        assertFalse(probe(cat(bytes(0xCA, 0xFE, 0xBA, 0xBE), "abcdefgh".getBytes())).text());
    }

    @Test void probe_nulInAsciiText_isBinary() {
        byte[] b = repeat("plain text line\n", 100).getBytes(StandardCharsets.US_ASCII);
        b[100] = 0;
        TextProbe.Verdict v = probe(b);
        assertFalse(v.text());
        assertEquals("NUL character", v.reason());
    }

    @Test void probe_randomBytesWithoutNul_isBinary() {
        java.util.Random r = new java.util.Random(42);
        byte[] b = new byte[8192];
        for (int i = 0; i < b.length; i++) b[i] = (byte) (1 + r.nextInt(255));
        assertFalse(probe(b).text());
    }

    @Test void probe_highBytesOnly_isBinary() {
        byte[] b = new byte[4096];
        Arrays.fill(b, (byte) 0x85);
        TextProbe.Verdict v = probe(b);
        assertFalse(v.text());
        assertTrue(v.reason().startsWith("printable "), v.reason());
    }

    @Test void probe_exactlyNinetyPercentPrintable_isText() {
        TextProbe.Verdict v = probe(repeat("a", 90) + repeat("\u0007", 10));
        assertTrue(v.text(), v.describe());
        assertEquals(10, v.nonPrintable());
    }

    @Test void probe_justBelowNinetyPercentPrintable_isBinary() {
        TextProbe.Verdict v = probe(repeat("a", 899) + repeat("\u0007", 101));
        assertFalse(v.text());
        assertEquals("printable 89.9% < 90%", v.reason());
    }

    @Test void probe_c1ControlsCountAsNonPrintable() {
        TextProbe.Verdict v = probe(repeat("a", 50) + repeat("\u0085", 50));
        assertFalse(v.text());
        assertEquals(50, v.nonPrintable());
    }

    @Test void probe_formFeedAndTabNotCounted() {
        TextProbe.Verdict v = probe(repeat("a\f\t\r\n", 100));
        assertTrue(v.text());
        assertEquals(0, v.nonPrintable());
    }

    @Test void probe_escapeNotCounted_colouredLogIsText() {
        String line = "\u001B[31mERROR\u001B[0m something failed here today\n";
        TextProbe.Verdict v = probe(repeat(line, 100));
        assertTrue(v.text());
        assertEquals(0, v.nonPrintable());
    }

    @Test void probe_privateUseCounted() {
        TextProbe.Verdict v = probe(repeat("a", 50) + repeat("", 50));
        assertFalse(v.text());
        assertEquals(50, v.nonPrintable());
    }

    @Test void probe_replacementCharCounted() {
        // UTF-16LE with BOM and lone low surrogates (malformed) become U+FFFD
        byte[] b = cat(bytes(0xFF, 0xFE), repeat("a", 10).getBytes(StandardCharsets.UTF_16LE),
            bytes(0x00, 0xDC, 0x00, 0xDC, 0x00, 0xDC, 0x00, 0xDC, 0x00, 0xDC));
        TextProbe.Verdict v = probe(b);
        assertFalse(v.text());
        assertEquals(5, v.nonPrintable());
    }

    @Test void probe_minifiedJsAndBase64_areText() {
        assertTrue(probe(repeat("var a=function(b){return b+1};", 400)).text());
        assertTrue(probe(repeat("QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo=", 300)).text());
    }

    @Test void probe_nulBeyondProbeWindow_isText() {
        byte[] b = repeat("text\n", 3000).getBytes(StandardCharsets.US_ASCII);
        b[9000] = 0;
        assertTrue(probe(b).text());
    }

    @Test void decode_agreesWithProbeCharset() {
        byte[][] samples = {
            "plain\n".getBytes(StandardCharsets.UTF_8),
            "Привет\n".getBytes(StandardCharsets.UTF_8),
            "Größe\n".getBytes(StandardCharsets.ISO_8859_1),
            cat(bytes(0xEF, 0xBB, 0xBF), "bom\n".getBytes(StandardCharsets.UTF_8)),
            cat(bytes(0xFF, 0xFE), "wide\n".getBytes(StandardCharsets.UTF_16LE)),
            cat(bytes(0xFE, 0xFF), "wide\n".getBytes(StandardCharsets.UTF_16BE)),
        };
        for (byte[] s : samples) {
            TextProbe.Verdict v = probe(s);
            TextFileReader.Detected d = TextFileReader.detect(s, s.length, false);
            assertEquals(d.charset(), v.charset());
        }
    }

    @Test void decode_utf16Bom_stripsBomAndDecodes() {
        byte[] b = cat(bytes(0xFF, 0xFE), "héllo\n".getBytes(StandardCharsets.UTF_16LE));
        assertEquals("héllo\n", TextFileReader.decode(b));
        byte[] be = cat(bytes(0xFE, 0xFF), "héllo\n".getBytes(StandardCharsets.UTF_16BE));
        assertEquals("héllo\n", TextFileReader.decode(be));
    }

    @Test void decode_utf8Bom_keepsOffsetsEqualToRawBytes() {
        byte[] b = cat(bytes(0xEF, 0xBB, 0xBF), "héllo\n".getBytes(StandardCharsets.UTF_8));
        String s = TextFileReader.decode(b);
        assertEquals('﻿', s.charAt(0));
        assertEquals(b.length, s.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test void decode_latin1Fallback_stillWorks() {
        assertEquals("Größe", TextFileReader.decode("Größe".getBytes(StandardCharsets.ISO_8859_1)));
    }

    @Test void filterFile_pdfIsBinary_utf16IsAccepted() throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("probe");
        try {
            java.nio.file.Path pdf = dir.resolve("a.pdf");
            java.nio.file.Files.writeString(pdf, "%PDF-1.4\nhello\n");
            java.nio.file.Path w = dir.resolve("w.txt");
            java.nio.file.Files.write(w, cat(bytes(0xFF, 0xFE), "hi\n".getBytes(StandardCharsets.UTF_16LE)));
            assertEquals(CorpusFilter.SkipReason.BINARY, CorpusFilter.filterFile(pdf, java.nio.file.Files.size(pdf), 0));
            assertEquals(CorpusFilter.SkipReason.ACCEPTED, CorpusFilter.filterFile(w, java.nio.file.Files.size(w), 0));
        } finally {
            for (java.io.File f : dir.toFile().listFiles()) f.delete();
            dir.toFile().delete();
        }
    }
}
