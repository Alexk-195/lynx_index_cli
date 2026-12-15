// @file_purpose Tests of the regex to trigram query tree (ticket 3025): table regex -> tree, conservative constructs, property test (a regex match implies the tree on the line's grams), evaluation on index segments against brute force.
// @keywords GrepQueryTreeTest GrepQueryTree extract alternation group class quantifier escape back reference look-around inline flag ignore case surrogate property random grammar fixed seed implied superset candidates AND OR ANY GrepIndexReader ticket 3025
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static org.junit.jupiter.api.Assertions.*;

public class GrepQueryTreeTest {

    @TempDir Path dir;

    private static void assertAny(String re) {
        assertFalse(GrepQueryTree.extract(re, false).usable(), re);
    }

    private static String t(String re) { return GrepQueryTree.extract(re, false).toString(); }

    // ---------------------------------------------------------------- extraction table

    @Test
    void literalsAlternationAndGroups() {
        assertEquals("\"kmalloc_node\"", t("kmalloc_node"));
        assertEquals("OR[\"kmalloc_node\", \"kzalloc_node\"]", t("kmalloc_node|kzalloc_node"));
        assertAny("foo|ab");
        assertAny("a|b|c");
        assertAny("abc|");
        assertEquals("OR[\"foobaz\", \"barbaz\"]", t("(foo|bar)baz"));
        assertEquals("OR[\"foo\", \"barbaz\"]", t("foo|bar(baz)"));
        assertEquals("OR[\"foobaz\", \"barbaz\"]", t("(?:foo|bar)baz"));
        assertEquals("OR[\"foobaz\", \"barbaz\"]", t("(?<n>foo|bar)baz"));
        assertEquals("OR[\"foobaz\", \"barbaz\"]", t("(?>foo|bar)baz"));
        assertEquals("OR[\"foobarbaz\", \"foobaz\"]", t("foo(bar)?baz"));
        assertEquals("\"baz\"", t("(foo|bar|)baz"));
        assertEquals("OR[AND[\"foo\", \"bar\"], AND[\"baz\", \"qux\"]]", t("foo.bar|baz.qux"));
        assertEquals("OR[\"foo\", \"bar\"]", t("(foo|bar)+"));
        assertEquals("\"baz\"", t("(foo|bar)*baz"));
        assertEquals("OR[\"abab\", \"abcd\", \"cdab\", \"cdcd\"]", t("(ab|cd){2}"));
        assertEquals("OR[\"foo\", \"bar\"]", t("((foo)|((bar)))"));
        assertEquals("AND[\"foo\", \"bar\"]", t("(foo|(foo))\\s*bar"));
    }

    @Test
    void quantifiers() {
        assertEquals("\"abc\"", t("abcd?"));
        assertEquals("\"abc\"", t("abcd*"));
        assertEquals("\"abcd\"", t("abcd+"));
        assertEquals("\"abc\"", t("abcd{0,2}"));
        assertEquals("\"abcd\"", t("abcd{1,3}"));
        assertEquals("\"abcdd\"", t("abcd{2}"));
        assertEquals("\"foo\"", t("fo{2}"));
        assertEquals("\"abcabc\"", t("(abc){2}"));
        assertEquals("\"abc\"", t("(abc)+"));
        assertEquals("\"abc\"", t("abcd*?"));
        assertEquals("\"abcd\"", t("abcd++"));
        assertEquals("\"abcd\"", t("abcd+?"));
        assertEquals("AND[\"abc\", \"def\"]", t("(abc)+def"));
        assertEquals("\"def\"", t("abc*def"));
        assertEquals("\"def\"", t("(abc)*def"));
        assertEquals("\"def\"", t("(abc){0}def"));
        assertEquals("\"abcdef\"", t("abc(def){1}"));
        assertAny("(abc)?");
        assertAny("(abc){0,5}");
    }

    @Test
    void classesAndEscapes() {
        assertEquals("OR[\"acd\", \"bcd\"]", t("[ab]cd"));
        assertEquals("OR[\"acd\", \"bcd\", \"ccd\"]", t("[a-c]cd"));
        assertAny("[a-z]cd");
        assertAny("[a-z]+cd");
        assertEquals("AND[\"foo\", \"bar\"]", t("foo[^a]bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo[a-z&&[^x]]bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo[\\w]bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo[\\p{L}]bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo[[ab]]bar"));
        assertAny("foo[]a]bar"); // a leading ] is not guessed
        assertEquals(10, ((GrepQueryTree.Or) GrepQueryTree.extract("x[0-9]yz", false).root()).kids().size());
        assertEquals("OR[\"x-bb\", \"xabb\"]", t("x[a-]bb"));
        assertEquals("\"foo.bar\"", t("foo\\.bar"));
        assertEquals("\"foo(bar)\"", t("foo\\(bar\\)"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo\\dbar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo\\Sbar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo\\p{Alpha}bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo\\P{L}bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo.bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo.*bar"));
        assertEquals("AND[\"foo\", \"bar\"]", t("foo.+?bar"));
        assertEquals("\"Abc\"", t("\\x41bc"));
        assertEquals("\"Abc\"", t("\\u0041bc"));
        assertEquals("\"a\tc\"", t("a\\tc"));
        assertEquals("\"foo\"", t("\\bfoo\\b"));
        assertEquals("\"foobar\"", t("^foo\\Bbar$"));
        assertEquals("\"éab\"", t("éab"));
        assertEquals("\"café\"", t("caf\\u00e9"));
        assertEquals("\"€100\"", t("€100"));
    }

    @Test
    void conservativeConstructsGiveAnyOrWeakerTrees() {
        assertAny("\\Qfoo.bar\\E");
        assertAny("foo\\Qbar\\E");
        assertAny("foo\\Ebar");
        assertAny("(?s)foobar");
        assertAny("(?m)foobar");
        assertAny("(?x)foo bar");
        assertAny("(?u)foobar");
        assertAny("(?-i)foobar");
        assertAny("(?is)foobar");
        assertAny("(?U)foobar");
        assertAny("foo😀bar");
        assertAny("foo[😀]bar");
        assertEquals("\"foo\"", t("(foo)\\1"));
        assertEquals("\"foo\"", t("(?<x>foo)\\k<x>"));
        assertEquals("\"foo\"", t("(a)\\1foo"));
        assertEquals("\"foo\"", t("(a)\\10foo"), "a back reference swallows all following digits");
        assertEquals("\"foo\"", t("\\012foo"));
        assertEquals("\"bar\"", t("(?=foo)bar"));
        assertEquals("\"bar\"", t("(?!foo)bar"));
        assertEquals("\"bar\"", t("(?<=foo)bar"));
        assertEquals("\"bar\"", t("(?<!foo)bar"));
        assertEquals("\"foobar\"", t("foo(?=x)bar"), "zero-width parts are transparent");
        assertEquals("AND[\"foo\", \"bar\"]", t("foo\\b.bar"));
        assertAny("(?=foobar)");
        assertAny(".");
        assertAny(".*");
        assertAny("\\w+");
        assertAny("^$");
        assertAny("");
        assertAny("ab");
        assertAny("(a|b)c");
        assertAny("foo)");
        assertAny("*foo");
    }

    @Test
    void ignoreCaseThroughOptionAndInlineFlag() {
        assertEquals("(?i)\"KMalloc\"", GrepQueryTree.extract("KMalloc", true).toString());
        assertEquals("(?i)\"foo\"", t("(?i)foo"));
        assertEquals("(?i)\"foobar\"", t("foo(?i:bar)"));
        assertEquals("(?i)OR[\"foo\", \"bar\"]", t("(?i)foo|bar"));
        assertEquals("(?i)\"ller\"", GrepQueryTree.extract("müller", true).toString(), "non-ASCII is not folded by the scanner: unknown atom");
        assertEquals("(?i)ANY", t("(?i)éab"));
        assertEquals("(?i)AND[\"foo\", \"bar\"]", GrepQueryTree.extract("fooébar", true).toString().replace("é", ""));
        assertEquals("\"müller\"", t("müller"));
        GrepQueryTree ic = GrepQueryTree.extract("(?i)kmalloc", false);
        assertTrue(ic.ignoreCase());
        assertEquals(GrepQueryTree.extract("KMALLOC", true).gramCount(), ic.gramCount(), "grams are folded to lower case");
    }

    @Test
    void fixedLiteralsAndBytes() {
        assertEquals("\"kmalloc\"", GrepQueryTree.ofLiteral("kmalloc", false).toString());
        assertFalse(GrepQueryTree.ofLiteral("ab", false).usable());
        assertFalse(GrepQueryTree.ofLiteral("", false).usable());
        assertFalse(GrepQueryTree.ofLiteral("müller", true).usable());
        assertTrue(GrepQueryTree.ofLiteral("müller", false).usable());
        assertFalse(GrepQueryTree.ofLiteral("a😀b", false).usable());
        assertFalse(GrepQueryTree.ofBytes(new byte[]{'a', 'b'}, false).usable());
        assertEquals(5, GrepQueryTree.ofLiteral("kmalloc", false).gramCount());
        assertEquals(12, GrepQueryTree.extract("kmalloc_node|kzalloc_node", false).gramCount());
    }

    // ---------------------------------------------------------------- property test

    private static final String[] WORDS = {"abc", "bca", "ab", "c", "aab", "Abc", "ca", "bb", "abca", " ", "_", "b", "a", "cab"};
    private static final String[] ATOMS = {"\\.", "\\d", "\\w", "\\s", ".", "[ab]", "[a-c]", "[^a]", "[abc_]", "[a-b&&[^a]]", "\\b", "^", "$", "(?=a)", "(?!b)",
        "(?<=a)", "\\1", "(?i)", "\\x61", "\\u0062", "\\t", "\\p{Lower}", "[\\w]", "\\Qab\\E", "\\\\", "\\ ", "[ab\\-c]", "\\_"};
    private static final String[] QUANTS = {"", "", "", "*", "+", "?", "{2}", "{1,2}", "{0,1}", "{2,}", "*?", "+?", "??", "*+", "++", "{1,3}?"};

    private static String genRegex(Random r, int depth) {
        int n = 1 + r.nextInt(4);
        StringBuilder sb = new StringBuilder();
        boolean top = depth == 0;
        if (top && r.nextInt(12) == 0) sb.append("(?i)");
        for (int i = 0; i < n; i++) {
            int k = r.nextInt(10);
            String atom;
            if (k < 4) atom = WORDS[r.nextInt(WORDS.length)];
            else if (k < 6) atom = ATOMS[r.nextInt(ATOMS.length)];
            else if (depth < 3) {
                String inner = genRegex(r, depth + 1);
                if (r.nextInt(3) == 0) inner = inner + "|" + genRegex(r, depth + 1);
                String open = new String[]{"(", "(?:", "(?>", "(?<g>"}[r.nextInt(4)];
                atom = open + inner + ")";
            } else atom = WORDS[r.nextInt(WORDS.length)];
            // a quantifier binds the last character of a multi-character literal, like in the real engine
            sb.append(atom);
            if (!atom.endsWith("(?i)") && !atom.startsWith("\\Q")) sb.append(QUANTS[r.nextInt(QUANTS.length)]);
        }
        return sb.toString();
    }

    /** Line that aborts a runaway (exponential) backtracking match after a budget of character reads. */
    private static final class Budget implements CharSequence {
        private final String s;
        private int left = 20000;
        Budget(String s) { this.s = s; }
        @Override public int length() { return s.length(); }
        @Override public char charAt(int i) {
            if (--left < 0) throw new IllegalStateException("budget");
            return s.charAt(i);
        }
        @Override public CharSequence subSequence(int a, int b) { return new Budget(s.substring(a, b)); }
        @Override public String toString() { return s; }
    }

    private static String genLine(Random r) {
        String alphabet = "abcabcabcAB _.é";
        int len = r.nextInt(24);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < len; i++) sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
        return sb.toString();
    }

    @Test
    void everyMatchImpliesTheTreeOnTheLinesGrams() {
        Random rnd = new Random(3025);
        GrepGrams.Extractor ex = new GrepGrams.Extractor();
        int regexes = 0, usable = 0, matches = 0, usableMatches = 0, alternations = 0;
        for (int it = 0; it < 40000; it++) {
            String re = genRegex(rnd, 0);
            boolean ic = rnd.nextInt(4) == 0;
            Pattern p;
            try {
                p = Pattern.compile(re, ic ? Pattern.CASE_INSENSITIVE : 0);
            } catch (PatternSyntaxException e) {
                continue;
            }
            regexes++;
            GrepQueryTree tree = GrepQueryTree.extract(re, ic);
            if (tree.usable()) {
                usable++;
                if (tree.root() instanceof GrepQueryTree.Or) alternations++;
            }
            for (int l = 0; l < 25; l++) {
                String line = genLine(rnd);
                if (rnd.nextInt(3) == 0) line = line + re.replaceAll("[^abcAB _.]", "") + genLine(rnd); // make matches more likely
                try {
                    if (!p.matcher(new Budget(line)).find()) continue;
                } catch (IllegalStateException e) {
                    continue; // catastrophic backtracking of a generated regex
                }
                matches++;
                Set<Integer> grams = new HashSet<>();
                for (int g : ex.grams(line.getBytes(StandardCharsets.UTF_8))) grams.add(g);
                assertTrue(tree.matches(grams::contains), "regex /" + re + "/ ic=" + ic + " matches \"" + line + "\" but its tree " + tree + " is false on the line");
                if (tree.usable()) usableMatches++;
            }
        }
        assertTrue(regexes > 20000, "valid regexes: " + regexes);
        assertTrue(usable > 5000, "usable trees: " + usable);
        assertTrue(alternations > 500, "OR trees: " + alternations);
        assertTrue(matches > 20000 && usableMatches > 5000, "matches " + matches + ", with a usable tree " + usableMatches);
    }

    // ---------------------------------------------------------------- evaluation on segments

    private GrepIndexStore build(Map<String, byte[]> files, int maxDocs) throws IOException {
        Path sub = dir.resolve("seg" + maxDocs);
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

    private static void assertCands(Set<String> mustHave, List<GrepIndexStore.Candidate> c) {
        assertNotNull(c);
        assertTrue(names(c).containsAll(mustHave), "candidates " + names(c) + " must include " + mustHave);
    }

    private static Set<String> names(List<GrepIndexStore.Candidate> c) {
        Set<String> s = new TreeSet<>();
        for (GrepIndexStore.Candidate x : c) s.add(x.path());
        return s;
    }

    @Test
    void treeCandidatesAreExactForSmallCasesAndASupersetOfTheMatchingFiles() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("a", "kmalloc_node here\n".getBytes());
        files.put("b", "kzalloc_node there\n".getBytes());
        files.put("c", "kmalloc only\nand node\n".getBytes());
        files.put("d", "KMALLOC_NODE shout\n".getBytes());
        files.put("e", "nothing\n".getBytes());
        try (GrepIndexStore s = build(files, 1000)) {
            assertCands(Set.of("a", "b"), s.candidates(GrepQueryTree.extract("kmalloc_node|kzalloc_node", false), 6));
            assertFalse(names(s.candidates(GrepQueryTree.extract("kmalloc_node|kzalloc_node", false), 6)).contains("e"), "an alternation narrows the files");
            assertCands(Set.of("a", "b", "d"), s.candidates(GrepQueryTree.extract("kmalloc_node|kzalloc_node", true), 6));
            assertCands(Set.of("a", "d"), s.candidates(GrepQueryTree.extract("(?i)k(m)alloc_node", false), 6));
            assertCands(Set.of("a"), s.candidates(GrepQueryTree.extract("kmalloc.*here", false), 6));
            assertCands(Set.of("c"), s.candidates(GrepQueryTree.extract("kmalloc only", false), 6));
            assertEquals(Set.of(), names(s.candidates(GrepQueryTree.extract("zzzzz|yyyyy", false), 6)));
            assertEquals(Set.of(), names(s.candidates(GrepQueryTree.extract("kmalloc_node.*zzzzz", false), 6)));
            assertCands(Set.of("a", "c"), s.candidates(GrepQueryTree.extract("(kmalloc|zzzzz)", false), 6));
            assertNull(s.candidates(GrepQueryTree.extract("kmalloc|ab", false), 6), "an alternative without a literal makes the tree unusable");
            assertNull(s.candidates(GrepQueryTree.extract(".*", false), 6));
            assertEquals(names(s.candidates("kmalloc_node".getBytes(), false, 6)), names(s.candidates(GrepQueryTree.ofLiteral("kmalloc_node", false), 6)));
        }
    }

    @Test
    void randomTreesNeverLoseAFileThatSatisfiesThem() throws IOException {
        Random rnd = new Random(30251);
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int f = 0; f < 70; f++) {
            StringBuilder sb = new StringBuilder();
            for (int l = rnd.nextInt(6); l >= 0; l--) sb.append(genLine(rnd)).append('\n');
            files.put(String.format("f%03d", f), sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        List<String> keys = new ArrayList<>(files.keySet());
        GrepGrams.Extractor ex = new GrepGrams.Extractor();
        List<Set<Integer>> gramSets = new ArrayList<>();
        for (byte[] d : files.values()) {
            Set<Integer> g = new HashSet<>();
            for (int x : ex.grams(d)) g.add(x);
            gramSets.add(g);
        }
        int checked = 0, restricting = 0;
        for (int segDocs : new int[]{1000, 9}) {
            try (GrepIndexStore s = build(files, segDocs)) {
                for (int it = 0; it < 1500; it++) {
                    String re = genRegex(rnd, 0);
                    boolean ic = rnd.nextBoolean();
                    try { Pattern.compile(re); } catch (PatternSyntaxException e) { continue; }
                    GrepQueryTree tree = GrepQueryTree.extract(re, ic);
                    List<GrepIndexStore.Candidate> cand = s.candidates(tree, 1 + rnd.nextInt(6));
                    if (!tree.usable()) { assertNull(cand, re); continue; }
                    checked++;
                    Set<String> got = names(cand);
                    if (got.size() < files.size()) restricting++;
                    for (int i = 0; i < keys.size(); i++) {
                        if (tree.matches(gramSets.get(i)::contains)) {
                            assertTrue(got.contains(keys.get(i)), "file " + keys.get(i) + " satisfies " + tree + " of /" + re + "/ but is not a candidate");
                        }
                    }
                }
            }
        }
        assertTrue(checked > 300 && restricting > 100, "checked " + checked + ", restricting " + restricting);
    }
}
