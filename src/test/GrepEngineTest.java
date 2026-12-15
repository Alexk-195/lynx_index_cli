// @file_purpose Tests for the merged grep engine (BufferSearch whole-buffer path and line-based regex path): brute-force reference, windows, multi-line needles, UTF-8 policy, count mode, profile counters.
// @keywords GrepEngineTest BOM UTF-16 UTF-32 UTF-8 BOM Latin-1 encodings streamed buffered ticket 3021 grep brute force reference random needle window boundary multi-line CRLF lone CR huge line non-UTF-8 binary missing file count profile OrderedParallelScan regexNeedsNewline ticket 1890 1880
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

public class GrepEngineTest {

    @TempDir
    Path dir;

    private final List<GrepScanner.Item> items = new ArrayList<>();
    private long fixtureBytes;

    private void addBytes(String name, byte[] b) throws IOException {
        Files.write(dir.resolve(name), b);
        items.add(new GrepScanner.Item("proj/" + name, dir.resolve(name)));
        fixtureBytes += b.length;
    }

    private void add(String name, String content) throws IOException {
        addBytes(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private GrepScanner.Result scan(GrepQuery q, GrepScanner.Options o, int threads) {
        return GrepScanner.scan(q, o, items.iterator(), threads, null, 1000, () -> items.size());
    }

    /** {@code --fixed} (whole-buffer path). */
    private GrepScanner.Result scan(String needle, boolean nonUtf8, boolean count, int limit) {
        return scan(GrepScanner.compile(needle, true, false), new GrepScanner.Options(nonUtf8, count, limit), 2);
    }

    /** Regex (line-based path). */
    private GrepScanner.Result regex(String re, boolean nonUtf8, boolean count, int limit) {
        return scan(GrepScanner.compile(re, false, false), new GrepScanner.Options(nonUtf8, count, limit), 2);
    }

    private static List<String> rows(GrepScanner.Result r) {
        List<String> out = new ArrayList<>();
        for (GrepScanner.Match m : r.matches()) out.add(m.path() + ":" + m.line() + ":" + m.text());
        return out;
    }

    /** Naive reference: byte-by-byte search, distinct matching lines, '\n' terminated, trailing CR dropped. */
    private static List<String> reference(List<GrepScanner.Item> files, String needle) throws IOException {
        byte[] nd = needle.getBytes(StandardCharsets.UTF_8);
        List<String> out = new ArrayList<>();
        for (GrepScanner.Item it : files) {
            byte[] d = Files.readAllBytes(it.diskPath());
            int line = 1, lineStart = 0, lastReportedLineStart = -1;
            for (int i = 0; i + nd.length <= d.length; i++) {
                if (i > 0 && d[i - 1] == '\n') { line++; lineStart = i; }
                boolean eq = true;
                for (int k = 0; k < nd.length && eq; k++) eq = d[i + k] == nd[k];
                if (eq && lineStart != lastReportedLineStart) {
                    lastReportedLineStart = lineStart;
                    int e = lineStart;
                    while (e < d.length && d[e] != '\n') e++;
                    int e2 = (e > lineStart && d[e - 1] == '\r') ? e - 1 : e;
                    out.add(it.nodePath() + ":" + line + ":" + new String(d, lineStart, e2 - lineStart, StandardCharsets.UTF_8));
                }
            }
        }
        return out;
    }

    @Test
    void randomNeedlesEqualBruteForceOnEveryPath() throws IOException {
        Random rnd = new Random(1880);
        String alphabet = "abc\n\nab\r é";
        for (int f = 0; f < 25; f++) {
            StringBuilder sb = new StringBuilder();
            int n = rnd.nextInt(600);
            for (int i = 0; i < n; i++) sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
            add(String.format("r%02d.txt", f), sb.toString());
        }
        int limit = 100000;
        for (int t = 0; t < 120; t++) {
            StringBuilder nd = new StringBuilder();
            int len = 1 + rnd.nextInt(5);
            for (int i = 0; i < len; i++) nd.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
            String needle = nd.toString();
            List<String> expected = reference(items, needle);
            GrepQuery fixed = GrepScanner.compile(needle, true, false);
            assertEquals(expected, rows(scan(fixed, new GrepScanner.Options(true, false, limit), 1)), "whole 1 thread: " + needle);
            assertEquals(expected, rows(scan(fixed, new GrepScanner.Options(true, false, limit), 4)), "whole 4 threads: " + needle);
            // force the streaming path with tiny windows (window >= 4 * needle + 16 bytes)
            assertEquals(expected, rows(scan(fixed, new GrepScanner.Options(true, false, limit).streaming(0, 64), 3)),
                "streaming: " + needle);
            GrepScanner.Result cnt = scan(fixed, new GrepScanner.Options(true, true, limit).streaming(0, 64), 2);
            assertEquals(expected.size(), cnt.totalLines(), "count: " + needle);
            if (needle.indexOf('\n') < 0 && needle.indexOf('\r') < 0) { // CR before LF is not part of a line's text
                // line-based paths (regex, ignore case, streamed lines) must agree on needles without a newline
                GrepQuery re = GrepScanner.compile(Pattern.quote(needle), false, false);
                assertEquals(expected, rows(scan(re, new GrepScanner.Options(true, false, limit), 2)), "regex: " + needle);
                assertEquals(expected, rows(scan(re, new GrepScanner.Options(true, false, limit).streaming(0, 64), 2)),
                    "regex streamed lines: " + needle);
                assertEquals(expected.size(), scan(re, new GrepScanner.Options(true, true, limit).streaming(0, 64), 2).totalLines(),
                    "regex streamed count: " + needle);
                GrepQuery ic = GrepScanner.compile(needle, true, true);
                assertEquals(expected, rows(scan(ic, new GrepScanner.Options(true, false, limit), 2)), "ignore case: " + needle);
            }
        }
    }

    @Test
    void windowBoundaryNeedleFoundExactlyOnce() throws IOException {
        for (int pos = 150; pos < 300; pos++) {
            items.clear();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < pos; i++) sb.append(i % 37 == 36 ? '\n' : 'x');
            sb.append("NEEDLE");
            for (int i = 0; i < 90; i++) sb.append(i % 29 == 28 ? '\n' : 'y');
            add("w.txt", sb.toString());
            List<String> expected = reference(items, "NEEDLE");
            assertEquals(1, expected.size());
            assertEquals(expected, rows(scan(GrepScanner.compile("NEEDLE", true, false),
                new GrepScanner.Options(false, false, 10).streaming(0, 256), 1)), "pos " + pos);
        }
    }

    @Test
    void literalMultiLineOverlapStartEndAndUtf8() throws IOException {
        add("a.txt", "needle at start\nmiddle\nend needle");
        add("b.txt", "one\ntwo\nthree\nfour\n");
        add("c.txt", "aaaa\n");
        add("d.txt", "x foo x foo\nfoo\n");
        add("e.txt", "café 日本語 here\n");
        add("f.txt", "line1\r\nneedle crlf\r\nline3\r\n");
        assertEquals(List.of("proj/a.txt:1:needle at start", "proj/a.txt:3:end needle", "proj/f.txt:2:needle crlf"),
            rows(scan("needle", false, false, 50)));
        // multi-line needle: one row at the line where the match starts
        assertEquals(List.of("proj/b.txt:2:two"), rows(scan("two\nthree", false, false, 50)));
        assertEquals(List.of("proj/b.txt:4:four"), rows(scan("four\n", false, false, 50)));
        // overlapping occurrences on one line: one row
        assertEquals(List.of("proj/c.txt:1:aaaa"), rows(scan("aa", false, false, 50)));
        // two hits on one line = one row; the next line is another row
        assertEquals(List.of("proj/d.txt:1:x foo x foo", "proj/d.txt:2:foo"), rows(scan("foo", false, false, 50)));
        // UTF-8 needle
        assertEquals(List.of("proj/e.txt:1:café 日本語 here"), rows(scan("日本", false, false, 50)));
        assertEquals(1, scan("é", false, false, 50).matches().size());
        // case sensitive
        assertTrue(scan("NEEDLE", false, false, 50).matches().isEmpty());
        // CRLF: needle with \r\n matches byte-exactly
        assertEquals(List.of("proj/f.txt:1:line1"), rows(scan("line1\r\nneedle", false, false, 50)));
    }

    @Test
    void regexStaysLineBasedAndMultiLineHintsAndErrors() throws IOException {
        add("b.txt", "one\ntwo\nthree\nfour\n");
        assertTrue(regex("two\\nthree", false, false, 50).matches().isEmpty(), "a regex never spans lines");
        assertTrue(regex("two\nthree", false, false, 50).matches().isEmpty());
        assertEquals(1, regex("^two$", false, false, 50).matches().size());
        assertTrue(GrepScanner.regexNeedsNewline("two\\nthree"));
        assertTrue(GrepScanner.regexNeedsNewline("two\nthree"));
        assertFalse(GrepScanner.regexNeedsNewline("[^\\n]*foo"));
        assertFalse(GrepScanner.regexNeedsNewline("two\\\\nthree"));
        assertFalse(GrepScanner.regexNeedsNewline("kmalloc_\\w+"));
        assertThrows(IllegalArgumentException.class, () -> GrepScanner.compile("two\nthree", true, true));
        // --fixed --ignore_case without a newline still works
        assertEquals(1, scan(GrepScanner.compile("TWO", true, true), new GrepScanner.Options(false, false, 5), 1).matches().size());
    }

    @Test
    void loneCrDoesNotSplitAndCrlfIsStripped() throws IOException {
        add("mac.txt", "one\rfoo\rthree\r");
        add("dos.txt", "one\r\nfoo\r\nthree\r\n");
        List<String> expected = List.of("proj/mac.txt:1:one\rfoo\rthree", "proj/dos.txt:2:foo");
        assertEquals(expected, rows(scan("foo", false, false, 10)));
        assertEquals(expected, rows(regex("foo", false, false, 10)));
        // streamed line path follows the same rule
        GrepScanner.Result s = scan(GrepScanner.compile("foo", false, false), new GrepScanner.Options(false, false, 10).streaming(0, 64), 1);
        assertEquals(expected, rows(s));
    }

    @Test
    void limitCountAndSourceBreakdown() throws IOException {
        add("a.txt", "k\nk\nk\n");
        add("b.txt", "k k\nzz\nk\n");
        for (boolean fixed : new boolean[] {true, false}) {
            GrepQuery q = GrepScanner.compile("k", fixed, false);
            GrepScanner.Result lim = scan(q, new GrepScanner.Options(false, false, 4), 2);
            assertEquals(4, lim.matches().size());
            assertTrue(lim.truncated());
            assertTrue(lim.profile().earlyStop);
            assertEquals(List.of("proj/a.txt:1:k", "proj/a.txt:2:k", "proj/a.txt:3:k", "proj/b.txt:1:k k"), rows(lim));
            GrepScanner.Result all = scan(q, new GrepScanner.Options(false, false, 100), 2);
            assertFalse(all.truncated());
            assertEquals(5, all.matches().size());
            GrepScanner.Result cnt = scan(q, new GrepScanner.Options(false, true, 1), 2); // count ignores limit
            assertEquals(5, cnt.totalLines(), "fixed=" + fixed);
            assertEquals(5L, cnt.perSource().get("proj"));
            assertTrue(cnt.matches().isEmpty());
            assertFalse(cnt.truncated());
            assertEquals(2, cnt.profile().filesWithHits);
        }
    }

    @Test
    void binaryNonUtf8MissingAndProfileCounters() throws IOException {
        add("ok.txt", "needle ok\n");
        addBytes("bin.bin", new byte[] {0, 1, 2, 'n', 'e', 'e', 'd', 'l', 'e', '\n'});
        // hit sits in a valid-looking region but the file is invalid UTF-8 later on
        byte[] latin = "needle here\nfoo ".getBytes(StandardCharsets.UTF_8);
        byte[] bad = new byte[latin.length + 3];
        System.arraycopy(latin, 0, bad, 0, latin.length);
        bad[latin.length] = (byte) 0xe9; bad[latin.length + 1] = '\n'; bad[latin.length + 2] = 'x';
        addBytes("latin1.txt", bad);
        addBytes("nohit_latin1.txt", new byte[] {(byte) 0xff, 'a', '\n'});
        items.add(new GrepScanner.Item("proj/missing.txt", dir.resolve("missing.txt")));
        items.add(new GrepScanner.Item("proj/dir", dir));

        // whole-buffer path ("needle") and line-based path (class defeats the literal pre-filter)
        for (String pat : new String[] {"needle", "needl[e]"}) {
            boolean fixed = pat.equals("needle");
            GrepQuery q = GrepScanner.compile(pat, fixed, false);
            String msg = "pattern " + pat;
            GrepScanner.Result def = scan(q, new GrepScanner.Options(false, false, 50), 2);
            assertEquals(List.of("proj/bin.bin:1:\u0000\u0001\u0002needle", "proj/ok.txt:1:needle ok"),
                rows(def).stream().sorted().toList(), msg);
            GrepScanner.Profile p = def.profile();
            assertEquals(items.size(), p.filesListed, msg);
            assertEquals(4, p.filesOpened, msg);
            assertEquals(2, p.filesSkippedUnreadable, msg);
            assertEquals(1, p.filesBinary, msg);
            assertEquals(1, p.filesSkippedNonUtf8, msg);
            assertEquals(0, p.filesIncludedNonUtf8, msg);
            assertEquals(2, p.filesWithHits, msg);
            assertEquals(fixtureBytes, p.bytesRead, msg);
            assertEquals(2, p.threads, msg);

            GrepScanner.Result inc = scan(q, new GrepScanner.Options(true, false, 50), 2);
            assertEquals(List.of("proj/bin.bin:1:\u0000\u0001\u0002needle", "proj/latin1.txt:1:needle here", "proj/ok.txt:1:needle ok"),
                rows(inc).stream().sorted().toList(), msg);
            assertEquals(1, inc.profile().filesIncludedNonUtf8, msg);
            assertEquals(0, inc.profile().filesSkippedNonUtf8, msg);
            // count mode applies the same policy
            assertEquals(2, scan(q, new GrepScanner.Options(false, true, 50), 2).totalLines(), msg);
            assertEquals(3, scan(q, new GrepScanner.Options(true, true, 50), 2).totalLines(), msg);
        }
        // hit located after the invalid byte in a non-UTF-8 file, line text decoded leniently
        for (boolean fixed : new boolean[] {true, false}) {
            GrepScanner.Result later = scan(GrepScanner.compile("x", fixed, false), new GrepScanner.Options(true, false, 50), 2);
            assertTrue(rows(later).contains("proj/latin1.txt:3:x"), "fixed=" + fixed);
            GrepScanner.Result lenient = scan(GrepScanner.compile("foo", fixed, false), new GrepScanner.Options(true, false, 50), 2);
            assertEquals(List.of("proj/latin1.txt:2:foo �"), rows(lenient), "fixed=" + fixed);
            assertTrue(scan(GrepScanner.compile("foo", fixed, false), new GrepScanner.Options(false, false, 50), 2).matches().isEmpty());
        }
    }

    @Test
    void hugeLineShowsWindowAroundHit() throws IOException {
        StringBuilder sb = new StringBuilder("first\n");
        for (int i = 0; i < 3_000_000; i++) sb.append('a');
        sb.append("NEEDLE");
        for (int i = 0; i < 1000; i++) sb.append('b');
        sb.append("\nlast NEEDLE\n");
        add("huge.txt", sb.toString());
        for (boolean fixed : new boolean[] {true, false}) {
            GrepQuery q = GrepScanner.compile("NEEDLE", fixed, false);
            GrepScanner.Result r = scan(q, new GrepScanner.Options(false, false, 10), 1);
            assertEquals(2, r.matches().size(), "fixed=" + fixed);
            assertEquals(2, r.matches().get(0).line());
            assertTrue(r.matches().get(0).text().contains("NEEDLE"));
            assertTrue(r.matches().get(0).text().length() < 1100);
            assertEquals("last NEEDLE", r.matches().get(1).text());
            assertEquals(3, r.matches().get(1).line());
            // the streaming paths agree on line numbers
            GrepScanner.Result s = scan(q, new GrepScanner.Options(false, false, 10).streaming(1000, 1 << 20), 1);
            assertEquals(r.matches().stream().map(GrepScanner.Match::line).toList(),
                s.matches().stream().map(GrepScanner.Match::line).toList(), "fixed=" + fixed);
            assertEquals(1, s.profile().filesStreamed);
            assertTrue(s.matches().get(0).text().contains("NEEDLE"));
        }
    }

    @Test
    void shortLinesAreShownCompleteOnEveryPath() throws IOException {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < 2000; i++) line.append((char) ('a' + i % 26));
        line.append("NEEDLE");
        add("l.txt", line + "\n");
        for (boolean fixed : new boolean[] {true, false}) {
            GrepScanner.Result r = scan(GrepScanner.compile("NEEDLE", fixed, false), new GrepScanner.Options(false, false, 5), 1);
            assertEquals(line.toString(), r.matches().get(0).text(), "fixed=" + fixed);
        }
    }

    @Test
    void fixedAndRegexAgreeOnPlainFiles() throws IOException {
        add("a.c", "int kmalloc_node(void);\nstatic int x;\nkmalloc_node kmalloc_node\n\nlast kmalloc_node line");
        add("b.c", "no hit\n\n");
        add("c.c", "x\r\nkmalloc_node\r\n");
        GrepScanner.Result f = scan("kmalloc_node", false, false, 100);
        GrepScanner.Result r = regex("kmalloc_node", false, false, 100);
        assertEquals(rows(f), rows(r));
        assertEquals(4, f.matches().size());
    }

    /** Ticket 3021: the BOM is read from the buffer / open channel; every encoding of patterns_edge.tsv gives the same rows on every path. */
    @Test
    void encodingsGiveSameRowsOnBufferedAndStreamedPaths() throws IOException {
        String text = "int foo_init(void)\r\n{\r\n\treturn kmalloc_node;\r\n}\r\n// M\u00fcller gr\u00f6\u00dfe\r\n";
        addBytes("u8.c", text.getBytes(StandardCharsets.UTF_8));
        addBytes("u8bom.c", concatBytes(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, text.getBytes(StandardCharsets.UTF_8)));
        addBytes("u16le.c", concatBytes(new byte[] {(byte) 0xFF, (byte) 0xFE}, text.getBytes(StandardCharsets.UTF_16LE)));
        addBytes("u16be.c", concatBytes(new byte[] {(byte) 0xFE, (byte) 0xFF}, text.getBytes(StandardCharsets.UTF_16BE)));
        addBytes("u32le.c", concatBytes(new byte[] {(byte) 0xFF, (byte) 0xFE, 0, 0}, text.getBytes(java.nio.charset.Charset.forName("UTF-32LE"))));
        addBytes("u32be.c", concatBytes(new byte[] {0, 0, (byte) 0xFE, (byte) 0xFF}, text.getBytes(java.nio.charset.Charset.forName("UTF-32BE"))));
        addBytes("latin1.c", text.getBytes(StandardCharsets.ISO_8859_1));
        addBytes("short.c", new byte[] {(byte) 0xFF}); // shorter than any BOM
        addBytes("empty.c", new byte[0]);
        for (String pat : new String[] {"kmalloc_node", "foo_init\\(void\\)", "M\u00fcller", "(void)"}) {
            boolean fixed = !pat.contains("\\");
            GrepScanner.Options plain = new GrepScanner.Options(true, false, 1000);
            GrepScanner.Options streamed = new GrepScanner.Options(true, false, 1000).streaming(0, 64);
            GrepQuery q = GrepScanner.compile(pat, fixed, false);
            GrepQuery rq = GrepScanner.compile(fixed ? java.util.regex.Pattern.quote(pat) : pat, false, false);
            List<String> expected = rows(scan(q, plain, 1));
            assertFalse(expected.isEmpty(), pat);
            assertEquals(expected, rows(scan(q, streamed, 1)), "streamed: " + pat);
            assertEquals(expected, rows(scan(rq, plain, 1)), "regex: " + pat);
            assertEquals(expected, rows(scan(rq, streamed, 1)), "regex streamed: " + pat);
        }
        // the wide files are searched through their UTF-8 view: the same line numbers and text as the UTF-8 original
        List<String> u8 = rows(scan(GrepScanner.compile("kmalloc_node", true, false), new GrepScanner.Options(true, false, 1000), 1))
            .stream().filter(r -> r.startsWith("proj/u8.c")).map(r -> r.substring("proj/u8.c".length())).toList();
        for (String n : new String[] {"u16le.c", "u16be.c", "u32le.c", "u32be.c", "u8bom.c"}) {
            List<String> got = rows(scan(GrepScanner.compile("kmalloc_node", true, false),
                new GrepScanner.Options(true, false, 1000).streaming(0, 64), 1)).stream()
                .filter(r -> r.startsWith("proj/" + n)).map(r -> r.substring(("proj/" + n).length())).toList();
            assertEquals(u8, got, n);
        }
    }

    private static byte[] concatBytes(byte[] a, byte[] b) {
        byte[] r = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    @Test
    void orderedParallelScanKeepsOrderAndStopsEarly() {
        List<Integer> in = new ArrayList<>();
        for (int i = 0; i < 100; i++) in.add(i);
        List<Integer> seen = new ArrayList<>();
        OrderedParallelScan.<Integer, Integer>run(in.iterator(), 4, "t", i -> {
            if (i % 7 == 0) try { Thread.sleep(3); } catch (InterruptedException ignored) {}
            return i;
        }, r -> { seen.add(r); return r < 49; });
        assertEquals(50, seen.size());
        for (int i = 0; i < seen.size(); i++) assertEquals(i, seen.get(i));
    }
}
