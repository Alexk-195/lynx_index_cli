// @file_purpose Equality tests: GrepScanner (prefilter, whole-buffer fixed search, parallel ordered scan) versus the legacy readAllLines+regex scan, plus the lone-CR line rule.
// @keywords GrepScannerTest resolveTargets no count query ticket 3021 legacy equality grep literal regex ignore case limit binary non-UTF-8 CRLF lone CR line splitting requiredLiteral FilePathCursor tickets 1870 1890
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

public class GrepScannerTest {

    @TempDir
    Path dir;

    private List<GrepScanner.Item> items;

    @BeforeEach
    void setUp() throws IOException {
        items = new ArrayList<>();
        add("a_c.c", "int kmalloc_node(void);\nstatic int x;\nKMALLOC_NODE here\n\nlast kmalloc_node line");
        add("b_crlf.txt", "one\r\ntwo kmalloc_node\r\nthree\r\nfour kmalloc_node\r\nfive\n");
        add("c_empty.txt", "");
        add("d_nl.txt", "\n\n\nkmalloc_node\n\n");
        add("e_unicode.txt", "café kmalloc_node über\nnaïve STATIC\n");
        add("f_text.txt", "static a\nstatic b\nstatic c\nTODO(security): x\nfoo.bar and fooXbar\n");
        addBytes("g_binary.bin", new byte[] {0, 1, 2, (byte) 0xff, (byte) 0xfe, 'k', 'm', 'a', 'l', 'l', 'o', 'c', '_', 'n', 'o', 'd', 'e', '\n'});
        // matches appear in the first line, then invalid UTF-8: legacy skipped the whole file
        addBytes("h_latin1.txt", concat("kmalloc_node ok\n".getBytes(StandardCharsets.UTF_8), new byte[] {(byte) 0xe9, '\n'}));
        addBytes("i_nul.txt", "kmalloc_node\0x\nstatic\0\n".getBytes(StandardCharsets.UTF_8)); // NUL but valid UTF-8: still scanned
        items.add(new GrepScanner.Item("proj/missing.c", dir.resolve("missing.c")));
        items.add(new GrepScanner.Item("proj/dir", dir.resolve("sub")));
        Files.createDirectories(dir.resolve("sub"));
    }

    private void add(String name, String content) throws IOException {
        addBytes(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private void addBytes(String name, byte[] b) throws IOException {
        Files.write(dir.resolve(name), b);
        items.add(new GrepScanner.Item("proj/" + name, dir.resolve(name)));
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    /** Matches, regular files seen, truncated flag. */
    private record Ref(List<GrepScanner.Match> matches, long filesScanned, boolean truncated) {}

    /** The pre-ticket-1870 algorithm, verbatim in behaviour (valid for files without lone CR). */
    private Ref legacy(String pat, boolean fixed, boolean icase, int limit) {
        int flags = (fixed ? Pattern.LITERAL : 0) | (icase ? Pattern.CASE_INSENSITIVE : 0);
        Pattern regex = Pattern.compile(pat, flags);
        List<GrepScanner.Match> matches = new ArrayList<>();
        long scanned = 0;
        boolean truncated = false;
        outer:
        for (GrepScanner.Item it : items) {
            if (!Files.isRegularFile(it.diskPath())) continue;
            scanned++;
            List<String> lines;
            try {
                lines = Files.readAllLines(it.diskPath());
            } catch (IOException e) {
                continue;
            }
            for (int i = 0; i < lines.size(); i++) {
                if (regex.matcher(lines.get(i)).find()) {
                    matches.add(new GrepScanner.Match(it.nodePath(), i + 1, lines.get(i)));
                    if (matches.size() >= limit) { truncated = true; break outer; }
                }
            }
        }
        return new Ref(matches, scanned, truncated);
    }

    private Ref fast(String pat, boolean fixed, boolean icase, int limit, int threads) {
        GrepScanner.Result r = GrepScanner.scan(GrepScanner.compile(pat, fixed, icase),
            new GrepScanner.Options(false, false, limit), items.iterator(), threads, null, 1000, () -> items.size());
        return new Ref(r.matches(), r.profile().filesOpened, r.truncated());
    }

    private void assertSame(String pat, boolean fixed, boolean icase, int limit) {
        Ref expected = legacy(pat, fixed, icase, Math.max(1, limit));
        for (int threads : new int[] {1, 4}) {
            Ref actual = fast(pat, fixed, icase, limit, threads);
            String msg = "pattern=" + pat + " fixed=" + fixed + " icase=" + icase + " limit=" + limit + " threads=" + threads;
            assertEquals(expected.matches(), actual.matches(), msg);
            assertEquals(expected.truncated(), actual.truncated(), msg);
            if (!expected.truncated()) assertEquals(expected.filesScanned(), actual.filesScanned(), msg);
        }
    }

    @Test
    void literalMatchesEqualLegacy() {
        assertSame("kmalloc_node", true, false, 50);
        assertSame("static", true, false, 50);
        assertSame("café", true, false, 50);
        assertSame("zzz_absent", true, false, 50);
        assertSame("", true, false, 50);
    }

    @Test
    void regexMatchesEqualLegacy() {
        assertSame("kmalloc_\\w+", false, false, 50);
        assertSame("^static", false, false, 50);
        assertSame("TODO\\(security\\)", false, false, 50);
        assertSame("foo\\.bar", false, false, 50);
        assertSame("foo.bar", false, false, 50);
        assertSame("^$", false, false, 50);
        assertSame("node$", false, false, 50);
        assertSame("(kmalloc|static)_?\\w*", false, false, 50);
        assertSame("kmalloc_nodes?", false, false, 50);
        assertSame("kmalloc_nodex*", false, false, 50);
        assertSame("kmalloc_node{1,2}", false, false, 50);
        assertSame("kmalloc_nod+e", false, false, 50);
        assertSame("[k]malloc", false, false, 50);
    }

    @Test
    void ignoreCaseEqualsLegacy() {
        assertSame("kmalloc_node", true, true, 50);
        assertSame("STATIC", true, true, 50);
        assertSame("kmalloc_NODE", false, true, 50);
        assertSame("NAÏVE", true, true, 50);
        assertSame("cafÉ", true, true, 50);
    }

    @Test
    void limitEqualsLegacy() {
        for (int limit : new int[] {1, 2, 3, 5, 7, 100}) {
            assertSame("kmalloc_node", true, false, limit);
            assertSame("static", false, false, limit);
        }
        assertSame("kmalloc_node", true, false, 0); // legacy still returned the first match
    }

    @Test
    void binaryAndNonUtf8FilesAreSkipped() {
        Ref r = fast("kmalloc_node", true, false, 100, 2);
        List<String> paths = r.matches().stream().map(GrepScanner.Match::path).distinct().toList();
        assertFalse(paths.contains("proj/g_binary.bin"));
        assertFalse(paths.contains("proj/h_latin1.txt"), "file with invalid UTF-8 must be skipped entirely");
        assertTrue(paths.contains("proj/i_nul.txt"), "valid-UTF-8 file with NUL bytes is still scanned (legacy behaviour)");
        assertEquals(legacy("kmalloc_node", true, false, 100).matches(), r.matches());
    }

    @Test
    void missingFilesAndDirsAreNotCounted() {
        Ref r = fast("nothing_here_zzz", true, false, 10, 2);
        assertTrue(r.matches().isEmpty());
        assertEquals(items.size() - 2, r.filesScanned());
    }

    @Test
    void randomPatternsEqualLegacy() throws IOException {
        Random rnd = new Random(1870);
        String alphabet = "abé \n\r_.A";
        for (int f = 0; f < 15; f++) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 200; i++) sb.append(alphabet.charAt(rnd.nextInt(alphabet.length())));
            add("rnd" + f + ".txt", sb.toString().replaceAll("\r(?!\n)", "r")); // no lone CR: that is the one documented change
        }
        String[] regexes = {"ab_", "a.b", "ab+_", "\\.A", "bé a", "AAA|bbb", "a*b_", "^ab", "ab_$"};
        for (String re : regexes) {
            assertSame(re, false, false, 1000);
            assertSame(re, false, true, 1000);
        }
        for (int k = 0; k < 40; k++) {
            StringBuilder p = new StringBuilder();
            int len = 1 + rnd.nextInt(4);
            for (int i = 0; i < len; i++) p.append("abé_A. ".charAt(rnd.nextInt(7)));
            assertSame(p.toString(), true, false, 1000);
            assertSame(p.toString(), true, true, 1000);
        }
    }

    @Test
    void loneCarriageReturnDoesNotSplitLines() throws IOException {
        // the one intentional change versus the pre-1890 grep, which split at \r, \n and \r\n
        add("cr.txt", "one\rfoo here\rthree\n");
        add("mix.txt", "a\r\nfoo\r\nb\rfoo c\n");
        for (boolean fixed : new boolean[] {true, false}) {
            for (boolean icase : new boolean[] {false, true}) {
                List<String> rows = fast("foo", fixed, icase, 100, 2).matches().stream()
                    .filter(m -> m.path().equals("proj/cr.txt") || m.path().equals("proj/mix.txt"))
                    .map(m -> m.path() + ":" + m.line() + ":" + m.text()).toList();
                assertEquals(List.of("proj/cr.txt:1:one\rfoo here\rthree", "proj/mix.txt:2:foo", "proj/mix.txt:3:b\rfoo c"),
                    rows, "fixed=" + fixed + " icase=" + icase);
            }
        }
        // the line text keeps a lone CR, a CR before LF is not part of the text, ^ and $ see the CRLF line ends
        assertEquals(List.of("proj/mix.txt:2:foo"), fast("^foo$", false, false, 100, 1).matches().stream()
            .filter(m -> m.path().equals("proj/mix.txt")).map(m -> m.path() + ":" + m.line() + ":" + m.text()).toList());
    }

    @Test
    void requiredLiteralExtraction() {
        assertEquals("kmalloc_node", GrepScanner.requiredLiteral("kmalloc_node"));
        assertEquals("kmalloc_", GrepScanner.requiredLiteral("^kmalloc_\\w+$"));
        assertEquals("TODO(security)", GrepScanner.requiredLiteral("TODO\\(security\\)"));
        assertEquals("abc", GrepScanner.requiredLiteral("abcd?"));
        assertEquals("abc", GrepScanner.requiredLiteral("abcd*"));
        assertEquals("abcd", GrepScanner.requiredLiteral("abcd+"));
        assertEquals("abc", GrepScanner.requiredLiteral("abcd{0,2}"));
        assertNull(GrepScanner.requiredLiteral("foo|bar"));
        assertNull(GrepScanner.requiredLiteral("(foo)bar"));
        assertNull(GrepScanner.requiredLiteral("[a-z]+"));
        assertNull(GrepScanner.requiredLiteral("\\d+"));
    }

    /** Ticket 3021: an unscoped grep lists the projects without the chunk / file counts of listAllWithCounts. */
    @Test
    void resolveTargetsOfAllSourcesRunsNoCountQuery() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), dir.resolve("targets.db").toString());
        try {
            Projects setup = new Projects(Database.getConnection());
            Database.inTransaction(() -> { setup.ensureProject("zeta", "/z"); setup.ensureProject("alpha", "/a"); });
            List<String> sql = new ArrayList<>();
            java.sql.Connection real = Database.getConnection();
            java.sql.Connection traced = (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {java.sql.Connection.class}, (p, m, a) -> {
                    if (m.getName().equals("prepareStatement") || m.getName().equals("createStatement")) {
                        Object st = m.invoke(real, a);
                        if (a != null && a.length > 0 && a[0] instanceof String q) sql.add(q);
                        return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[] {m.getReturnType()}, (p2, m2, a2) -> {
                                if (a2 != null && a2.length > 0 && a2[0] instanceof String q) sql.add(q);
                                return m2.invoke(st, a2);
                            });
                    }
                    return m.invoke(real, a);
                });
            List<Projects.Entry> t = NodeItemIterator.resolveTargets(new Projects(traced), List.of(), null);
            assertEquals(List.of("alpha", "zeta"), t.stream().map(Projects.Entry::name).toList());
            assertEquals(List.of("/a", "/z"), t.stream().map(Projects.Entry::path).toList());
            assertFalse(sql.isEmpty(), "the proxy saw the queries");
            for (String q : sql) assertFalse(q.toUpperCase().contains("COUNT("), q);
        } finally {
            Database.close();
        }
    }

    @Test
    void nodePathCursorStreamsFilesInPathOrder() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), dir.resolve("cursor.db").toString());
        try {
            Projects projects = new Projects(Database.getConnection());
            Nodes nodes = new Nodes(Database.getConnection());
            long pid = Database.inTransaction(() -> projects.ensureWithRootNode("p", dir.toString(), nodes)).id();
            Database.inTransaction(() -> {
                nodes.addOrUpdate(pid, null, Nodes.TYPE_FILE, "p/z.c", 1L, 1L);
                nodes.addOrUpdate(pid, null, Nodes.TYPE_FILE, "p/a.c", 1L, 1L);
                nodes.addOrUpdate(pid, null, Nodes.TYPE_FILE, "p/m.c", 1L, 1L);
            });
            List<String> streamed = new ArrayList<>();
            try (Nodes.FilePathCursor c = nodes.openFilePathCursor(pid)) {
                while (c.next()) streamed.add(c.path());
            }
            assertEquals(nodes.listFilesByProject(pid).stream().map(Nodes.Entry::path).toList(), streamed);
            assertEquals(List.of("p/a.c", "p/m.c", "p/z.c"), streamed);
        } finally {
            Database.close();
        }
    }

    // -- Ticket 2300: wall-time bound for MCP calls --

    @Test
    void maxSeconds_interruptsPathologicalRegex_andReturnsPartialResult() {
        // (.*a){10}[^a] backtracks combinatorially on a line of only 'a' (JDK memoization does not cover it)
        items.clear();
        try {
            add("0_evil.txt", "a".repeat(40) + "\n");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        long t0 = System.nanoTime();
        GrepScanner.Result r = GrepScanner.scan(GrepScanner.compile("(.*a){10}[^a]", false, false),
            new GrepScanner.Options(false, false, 50).maxSeconds(1), items.iterator(), 2, null, 1000, () -> items.size());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(r.profile().timedOut, "scan must report the deadline");
        assertTrue(r.truncated());
        assertTrue(ms < 10_000, "deadline must stop the scan promptly, took " + ms + " ms");
    }

    @Test
    void maxSeconds_zero_isUnbounded_andNormalScanIsNotTimedOut() {
        GrepScanner.Result r = GrepScanner.scan(GrepScanner.compile("kmalloc_node", true, false),
            new GrepScanner.Options(false, false, 50).maxSeconds(30), items.iterator(), 2, null, 1000, () -> items.size());
        assertFalse(r.profile().timedOut);
        assertFalse(r.matches().isEmpty());
    }
}
