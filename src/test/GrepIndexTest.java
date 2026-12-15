// @file_purpose Tests for the grep trigram index (ticket 3022): gram extraction over all byte values, encodings through the grep view, windows, ASCII ignore-case variants, candidates superset property against brute force and the real scanner, shared grepView.
// @keywords GrepIndexTest GrepGrams Extractor grepView UTF-16 UTF-32 BOM Latin-1 CRLF NUL bytes 0x80 window overlap stream threshold ignore case variants candidates superset property random brute force GrepScanner BufferSearch GrepLineScanner shared function ticket 3022
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class GrepIndexTest {

    @TempDir Path dir;

    private static int gram(int a, int b, int c) { return (a << 16) | (b << 8) | c; }

    private static Set<Integer> bruteGrams(byte[] d) {
        Set<Integer> s = new TreeSet<>();
        for (int i = 0; i + 2 < d.length; i++) s.add(gram(d[i] & 0xff, d[i + 1] & 0xff, d[i + 2] & 0xff));
        return s;
    }

    private static Set<Integer> toSet(int[] a) {
        Set<Integer> s = new TreeSet<>();
        for (int g : a) assertTrue(s.add(g), "grams must be distinct");
        return s;
    }

    private static boolean contains(byte[] hay, byte[] needle, boolean foldAscii) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int k = 0; k < needle.length; k++) {
                int a = hay[i + k] & 0xff, b = needle[k] & 0xff;
                if (foldAscii) { a = lower(a); b = lower(b); }
                if (a != b) continue outer;
            }
            return true;
        }
        return false;
    }

    private static int lower(int v) { return v >= 'A' && v <= 'Z' ? v + 32 : v; }

    private static byte[] wide(String text, Charset cs, int... bom) {
        byte[] body = text.getBytes(cs);
        byte[] r = new byte[bom.length + body.length];
        for (int i = 0; i < bom.length; i++) r[i] = (byte) bom[i];
        System.arraycopy(body, 0, r, bom.length, body.length);
        return r;
    }

    private GrepIndexStore build(Path sub, Map<String, byte[]> files) throws IOException {
        return build(sub, files, GrepIndexWriter.DEFAULT_MAX_DOCS);
    }

    /** Indexes the files with node ids 1.. in map order through addFile (so the real read path is used). */
    private GrepIndexStore build(Path sub, Map<String, byte[]> files, int maxDocs) throws IOException {
        Path idx = sub.resolve("idx");
        Path src = sub.resolve("src");
        Files.createDirectories(src);
        GrepIndexWriter w = new GrepIndexWriter(idx, 7, GrepIndexWriter.DEFAULT_MAX_BYTES, maxDocs, GrepIndexWriter.DEFAULT_MAX_PAIRS);
        long id = 1;
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            Path f = src.resolve(e.getKey());
            Files.write(f, e.getValue());
            w.addFile(id++, 0, e.getKey(), f, Long.MAX_VALUE, 1 << 20);
        }
        w.finish();
        return GrepIndexStore.open(idx);
    }

    private static Set<String> names(List<GrepIndexStore.Candidate> c) {
        Set<String> s = new TreeSet<>();
        for (GrepIndexStore.Candidate x : c) s.add(x.path());
        return s;
    }

    // ---------------------------------------------------------------- gram extraction

    @Test
    void extractorMatchesBruteForceOverEveryByteValue() {
        byte[] d = new byte[256 * 4];
        for (int i = 0; i < d.length; i++) d[i] = (byte) (i * 7 + i / 256);
        GrepGrams.Extractor ex = new GrepGrams.Extractor();
        assertEquals(bruteGrams(d), toSet(ex.grams(d)));
        // the extractor is reusable: a second buffer is not polluted by the first
        byte[] e = "xyz".getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(Set.of(gram('x', 'y', 'z')), toSet(ex.grams(e)));
    }

    @Test
    void gramsKeepSymbolsCrLfNulAndHighBytes() {
        byte[] d = {'a', '\r', '\n', 0, 'b', '{', (byte) 0x80, (byte) 0xff, '#'};
        Set<Integer> g = toSet(new GrepGrams.Extractor().grams(d));
        assertEquals(bruteGrams(d), g);
        assertTrue(g.contains(gram('a', '\r', '\n')));
        assertTrue(g.contains(gram('\r', '\n', 0)));
        assertTrue(g.contains(gram('\n', 0, 'b')));
        assertTrue(g.contains(gram('b', '{', 0x80)));
        assertTrue(g.contains(gram(0x80, 0xff, '#')));
        assertEquals(7, g.size());
    }

    @Test
    void shortAndEmptyInputsHaveNoGramsButAreIndexed() throws IOException {
        GrepGrams.Extractor ex = new GrepGrams.Extractor();
        assertEquals(0, ex.grams(new byte[0]).length);
        assertEquals(0, ex.grams(new byte[]{1}).length);
        assertEquals(0, ex.grams(new byte[]{1, 2}).length);
        assertEquals(1, ex.grams(new byte[]{1, 2, 3}).length);
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("empty", new byte[0]);
        files.put("one", new byte[]{'a'});
        files.put("two", new byte[]{'a', 'b'});
        files.put("three", "abc".getBytes());
        try (GrepIndexStore s = build(dir, files)) {
            assertEquals(4, s.totalDocs(), "files without grams are still listed in the doc table");
            assertEquals(Set.of("three"), names(s.candidates("abc".getBytes(), false, 6)));
            assertNull(s.candidates("ab".getBytes(), false, 6), "a literal under 3 bytes is not applicable");
            assertNull(s.candidates(new byte[0], false, 6));
            assertNull(s.candidates(null, false, 6));
        }
    }

    // ---------------------------------------------------------------- grep view and encodings

    @Test
    void grepViewIsRawExceptForWideBomFiles() {
        byte[] latin1 = {'c', 'a', 'f', (byte) 0xe9, ' ', 'x'};
        assertSame(latin1, TextFileReader.grepView(latin1), "Latin-1 and invalid UTF-8 stay raw, no copy");
        byte[] utf8Bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF, 'a', 'b', 'c'};
        assertSame(utf8Bom, TextFileReader.grepView(utf8Bom), "UTF-8 BOM bytes are searched too");
        byte[] u16 = wide("héllo wörld", StandardCharsets.UTF_16LE, 0xFF, 0xFE);
        assertArrayEquals("héllo wörld".getBytes(StandardCharsets.UTF_8), TextFileReader.grepView(u16));
        assertEquals(0, TextFileReader.grepView(new byte[0]).length);
    }

    @Test
    void wideBomFilesAreIndexedThroughTheirUtf8View() throws IOException {
        String text = "the quick naïve fox 中文 jumps\r\nover";
        Charset u32le = Charset.forName("UTF-32LE"), u32be = Charset.forName("UTF-32BE");
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("u16le", wide(text, StandardCharsets.UTF_16LE, 0xFF, 0xFE));
        files.put("u16be", wide(text, StandardCharsets.UTF_16BE, 0xFE, 0xFF));
        files.put("u32le", wide(text, u32le, 0xFF, 0xFE, 0, 0));
        files.put("u32be", wide(text, u32be, 0, 0, 0xFE, 0xFF));
        files.put("plain", text.getBytes(StandardCharsets.UTF_8));
        files.put("other", "nothing here".getBytes());
        try (GrepIndexStore s = build(dir, files)) {
            Set<String> all = Set.of("u16le", "u16be", "u32le", "u32be", "plain");
            for (String lit : new String[]{"quick naïve", "中文", "fox 中", "jumps\r\nover"}) {
                assertEquals(all, names(s.candidates(lit.getBytes(StandardCharsets.UTF_8), false, 6)), lit);
            }
            // the raw wide bytes (NUL between letters) are NOT what is indexed
            assertTrue(names(s.candidates(new byte[]{'q', 0, 'u'}, false, 6)).isEmpty());
        }
    }

    @Test
    void latin1AndInvalidUtf8AreIndexedByRawBytes() throws IOException {
        byte[] latin1 = {'c', 'a', 'f', (byte) 0xe9, ' ', 'c', 'r', (byte) 0xe8, 'm', 'e'};
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("l1", latin1);
        files.put("u8", "café crème".getBytes(StandardCharsets.UTF_8));
        try (GrepIndexStore s = build(dir, files)) {
            assertEquals(Set.of("l1"), names(s.candidates(new byte[]{'f', (byte) 0xe9, ' '}, false, 6)));
            assertEquals(Set.of("u8"), names(s.candidates("fé ".getBytes(StandardCharsets.UTF_8), false, 6)));
        }
    }

    @Test
    void crlfNulAndLiteralSpanningNewline() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("crlf", "one two\r\nthree four\r\n".getBytes());
        files.put("lf", "one two\nthree four\n".getBytes());
        files.put("nul", new byte[]{'a', 'b', 0, 'c', 'd', 0, 0, 'e'});
        try (GrepIndexStore s = build(dir, files)) {
            assertEquals(Set.of("crlf"), names(s.candidates("two\r\nthree".getBytes(), false, 6)));
            assertEquals(Set.of("lf"), names(s.candidates("two\nthree".getBytes(), false, 6)));
            assertEquals(Set.of("nul"), names(s.candidates(new byte[]{'b', 0, 'c'}, false, 6)));
            assertEquals(Set.of("nul"), names(s.candidates(new byte[]{'d', 0, 0, 'e'}, false, 6)));
        }
    }

    // ---------------------------------------------------------------- ignore case

    @Test
    void asciiVariantsAreAtMostEightAndKeepNonLetters() {
        assertEquals(8, GrepGrams.variants(gram('a', 'b', 'c')).length);
        assertEquals(8, GrepGrams.variants(gram('A', 'b', 'C')).length);
        assertEquals(4, GrepGrams.variants(gram('a', '1', 'c')).length);
        assertArrayEquals(new int[]{gram('1', '_', 0xe9)}, GrepGrams.variants(gram('1', '_', 0xe9)));
        Set<Integer> v = toSet(GrepGrams.variants(gram('x', 'y', 'z')));
        assertTrue(v.contains(gram('X', 'y', 'z')) && v.contains(gram('x', 'Y', 'Z')) && v.contains(gram('X', 'Y', 'Z')));
        // only ASCII folds: the bytes of a non-ASCII letter never produce another byte
        Set<Integer> hi = toSet(GrepGrams.variants(gram(0xc3, 0x89, 'a')));
        assertEquals(Set.of(gram(0xc3, 0x89, 'a'), gram(0xc3, 0x89, 'A')), hi);
        assertEquals(Set.of(gram('a', 'b', 'c')), toSet(GrepGrams.queryGrams("ABC".getBytes(), true)));
        assertEquals(Set.of(gram('A', 'B', 'C')), toSet(GrepGrams.queryGrams("ABC".getBytes(), false)));
    }

    @Test
    void ignoreCaseCandidatesFindEveryAsciiCasing() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("lower", "call kmalloc here".getBytes());
        files.put("upper", "call KMALLOC here".getBytes());
        files.put("mixed", "call KmAlLoc here".getBytes());
        files.put("none", "call vmalloc here".getBytes());
        try (GrepIndexStore s = build(dir, files)) {
            assertEquals(Set.of("lower", "upper", "mixed"), names(s.candidates("kMalloc".getBytes(), true, 6)));
            assertEquals(Set.of("lower"), names(s.candidates("kmalloc".getBytes(), false, 6)));
            assertEquals(Set.of("upper"), names(s.candidates("KMALLOC".getBytes(), false, 6)));
        }
    }

    // ---------------------------------------------------------------- windows

    @Test
    void windowedExtractionEqualsWholeFileExtractionAtEveryWindowSize() throws IOException {
        Random rnd = new Random(3022);
        for (int t = 0; t < 12; t++) {
            byte[] d = new byte[rnd.nextInt(400)];
            for (int i = 0; i < d.length; i++) d[i] = (byte) ("abc\n\r".charAt(rnd.nextInt(5)) + (rnd.nextInt(9) == 0 ? 0x80 : 0));
            Path f = dir.resolve("w" + t);
            Files.write(f, d);
            Path whole = dir.resolve("whole" + t);
            GrepIndexWriter w0 = new GrepIndexWriter(whole, 1);
            w0.add(1, 0, "f", d);
            w0.finish();
            Set<Integer> expected = bruteGrams(d);
            for (int win : new int[]{5, 6, 7, 8, 13, 64, 399, 400, 401, 4096}) {
                Path out = dir.resolve("win" + t + "_" + win);
                GrepIndexWriter w = new GrepIndexWriter(out, 1);
                w.addFile(1, 0, "f", f, 0, win);
                w.finish();
                try (GrepIndexStore s = GrepIndexStore.open(out); GrepIndexStore sw = GrepIndexStore.open(whole)) {
                    GrepIndexReader r = s.readers().get(0);
                    assertEquals(sw.readers().get(0).gramCount(), r.gramCount(), "window " + win);
                    assertEquals(expected.size(), r.gramCount(), "window " + win);
                    for (int g : expected) assertArrayEquals(new int[]{0}, r.postings(g), "window " + win + " gram " + g);
                }
            }
        }
    }

    @Test
    void gramSpanningAWindowEdgeIsFound() throws IOException {
        // window of 8 bytes: every position of a 5 byte literal relative to the edges is covered
        for (int pad = 0; pad < 20; pad++) {
            byte[] d = ("_".repeat(pad) + "HELLO" + "_".repeat(20)).getBytes();
            Path f = dir.resolve("e" + pad);
            Files.write(f, d);
            Path out = dir.resolve("eidx" + pad);
            GrepIndexWriter w = new GrepIndexWriter(out, 1);
            w.addFile(1, 0, "f", f, 0, 8);
            w.finish();
            try (GrepIndexStore s = GrepIndexStore.open(out)) {
                assertEquals(1, s.candidates("HELLO".getBytes(), false, 6).size(), "pad " + pad);
                assertEquals(1, s.candidates("LLO_".getBytes(), false, 6).size(), "pad " + pad);
            }
        }
    }

    @Test
    void largeWideBomFileIsReadWholeThroughTheGrepViewEvenAboveTheStreamThreshold() throws IOException {
        byte[] d = wide("wide file with ünïcode text", StandardCharsets.UTF_16LE, 0xFF, 0xFE);
        Path f = dir.resolve("w16");
        Files.write(f, d);
        Path out = dir.resolve("widx");
        GrepIndexWriter w = new GrepIndexWriter(out, 1);
        w.addFile(1, 0, "w16", f, 0, 16);
        w.finish();
        try (GrepIndexStore s = GrepIndexStore.open(out)) {
            assertEquals(1, s.candidates("with ünï".getBytes(StandardCharsets.UTF_8), false, 6).size());
        }
    }

    // ---------------------------------------------------------------- property: candidates are a superset

    @Test
    void candidatesAreASupersetOfTheFilesThatContainTheLiteral() throws IOException {
        Random rnd = new Random(30220);
        String alphabet = "abcAB\n\r _{}é#";
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int f = 0; f < 60; f++) {
            byte[] d = new byte[rnd.nextInt(300)];
            for (int i = 0; i < d.length; i++) {
                d[i] = rnd.nextInt(15) == 0 ? (byte) rnd.nextInt(256) : (byte) alphabet.charAt(rnd.nextInt(alphabet.length()));
            }
            if (f % 9 == 0) d = wide(new String(d, StandardCharsets.ISO_8859_1), f % 2 == 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE,
                f % 2 == 0 ? new int[]{0xFF, 0xFE} : new int[]{0xFE, 0xFF});
            files.put(String.format("f%03d", f), d);
        }
        List<byte[]> views = new ArrayList<>();
        for (byte[] d : files.values()) views.add(TextFileReader.grepView(d));
        List<String> keys = new ArrayList<>(files.keySet());
        for (int segs : new int[]{1000, 7}) {
            try (GrepIndexStore s = build(dir.resolve("p" + segs), files, segs)) {
                assertEquals(segs == 7 ? 9 : 1, s.segmentCount());
                for (int t = 0; t < 400; t++) {
                    byte[] src = views.get(rnd.nextInt(views.size()));
                    byte[] lit;
                    if (src.length < 4 || rnd.nextInt(5) == 0) {
                        lit = new byte[3 + rnd.nextInt(3)];
                        for (int i = 0; i < lit.length; i++) lit[i] = (byte) alphabet.charAt(rnd.nextInt(alphabet.length()));
                    } else {
                        int len = 3 + rnd.nextInt(Math.min(8, src.length - 2));
                        int st = rnd.nextInt(src.length - len + 1);
                        lit = Arrays.copyOfRange(src, st, st + len);
                        if (rnd.nextBoolean()) lit[rnd.nextInt(lit.length)] ^= (byte) (1 << rnd.nextInt(8)); // mutate
                    }
                    boolean ic = rnd.nextBoolean();
                    int maxLists = 1 + rnd.nextInt(6);
                    Set<String> cand = names(s.candidates(lit, ic, maxLists));
                    for (int i = 0; i < views.size(); i++) {
                        if (contains(views.get(i), lit, ic)) {
                            assertTrue(cand.contains(keys.get(i)), "file " + keys.get(i) + " contains the literal (ic=" + ic + ", maxLists=" + maxLists + ")");
                        }
                    }
                }
            }
        }
    }

    @Test
    void candidatesContainEveryFileTheRealScannerMatches() throws IOException {
        Random rnd = new Random(30221);
        String alphabet = "abAB \n\r\téx";
        Map<String, byte[]> files = new LinkedHashMap<>();
        List<GrepScanner.Item> items = new ArrayList<>();
        Path src = dir.resolve("scan");
        Files.createDirectories(src);
        for (int f = 0; f < 30; f++) {
            StringBuilder sb = new StringBuilder();
            for (int i = rnd.nextInt(200); i > 0; i--) sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
            byte[] d = f % 6 == 0 ? wide(sb.toString(), StandardCharsets.UTF_16BE, 0xFE, 0xFF) : sb.toString().getBytes(StandardCharsets.UTF_8);
            String name = String.format("s%02d.txt", f);
            files.put(name, d);
            Files.write(src.resolve(name), d);
            items.add(new GrepScanner.Item(name, src.resolve(name)));
        }
        try (GrepIndexStore s = build(dir.resolve("scanidx"), files)) {
            for (int t = 0; t < 150; t++) {
                StringBuilder lit = new StringBuilder();
                for (int i = 3 + rnd.nextInt(3); i > 0; i--) lit.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
                String needle = lit.toString();
                boolean ic = rnd.nextBoolean() && needle.indexOf('\n') < 0; // a multi-line needle is case-sensitive only
                GrepScanner.Result r = GrepScanner.scan(GrepScanner.compile(needle, true, ic), new GrepScanner.Options(true, false, 100000),
                    items.iterator(), 2, null, 1000, () -> items.size());
                Set<String> cand = names(s.candidates(needle.getBytes(StandardCharsets.UTF_8), ic, 6));
                for (GrepScanner.Match m : r.matches()) assertTrue(cand.contains(m.path()), "scanner matched " + m.path() + " for [" + needle + "] ic=" + ic);
            }
        }
    }

    // ---------------------------------------------------------------- shared grep view

    @Test
    void scannersAndIndexerGoThroughTheSharedGrepViewFunction() throws IOException {
        for (String f : new String[]{"src/lynxindex/BufferSearch.java", "src/lynxindex/GrepLineScanner.java", "src/lynxindex/GrepIndexWriter.java"}) {
            String code = Files.readString(Path.of(f));
            assertTrue(code.contains("TextFileReader.grepView("), f + " must use TextFileReader.grepView");
            assertFalse(code.contains(".toUtf8("), f + " must not convert to the UTF-8 view itself");
        }
    }
}
