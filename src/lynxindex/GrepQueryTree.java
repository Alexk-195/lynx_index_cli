// @file_purpose Regex to trigram query tree of the grep index (ticket 3025): AND of literal runs, OR for alternation and small classes, ANY for everything unknown; evaluation on a gram set; pure string logic.
// @keywords GrepQueryTree regex query tree trigram AND OR ANY alternation group character class expansion quantifier escape backreference look-around inline flag ignore case ASCII implied weaker never stronger conservative bail exact set cross product bound 16 grep index ticket 3025
package lynxindex;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntPredicate;

/**
 * What the grep index is asked for: a tree over literal strings that every match of the regex implies. {@link #extract} builds it
 * (as Russ Cox's codesearch does) from the Java regex; {@link GrepIndexReader#candidates(GrepQueryTree, int)} evaluates it on a
 * segment. Exactness rule: the tree may be weaker than the regex, never stronger, so a file without a match can be dropped but a
 * file with a match never is. Whenever a construct is not understood the answer is {@link #ANY} ("no restriction"); a regex whose
 * whole tree is ANY is scanned in full.
 *
 * <p>Handled: literal runs, {@code |}, groups (capturing, {@code (?:}, named, atomic), {@code ? * + {m,n}} with their lazy and
 * possessive forms, small character classes (at most {@value #MAX_SET} strings are kept as an "exact set" and joined with their
 * neighbours), escapes, {@code (?i)}. Zero-width constructs ({@code ^ $ \b} and look-around) contribute nothing. Everything else
 * ({@code .}, {@code \d}, big or negated classes, back references, {@code \p{..}}) is an unknown atom that ends the literal run.
 * {@code \Q..\E}, surrogates and inline flags other than {@code i} give ANY for the whole regex. {@code (?i)} anywhere makes the
 * whole tree case-insensitive (weaker). Case folding is ASCII only, like the scanner: a non-ASCII character in a
 * case-insensitive regex is an unknown atom.
 */
public final class GrepQueryTree {

    /** Largest number of alternative strings kept together (classes, alternations, {@code ?}); beyond it the parts become an AND. */
    static final int MAX_SET = 16;

    public sealed interface Node permits Any, Lit, And, Or {}

    /** No restriction. */
    public record Any() implements Node {
        @Override public String toString() { return "ANY"; }
    }

    /** A literal of at least three bytes (UTF-8): the AND of its grams. */
    public static final class Lit implements Node {
        private final byte[] bytes;
        Lit(byte[] bytes) { this.bytes = bytes; }
        public byte[] bytes() { return bytes.clone(); }
        byte[] raw() { return bytes; }
        @Override public boolean equals(Object o) { return o instanceof Lit l && java.util.Arrays.equals(bytes, l.bytes); }
        @Override public int hashCode() { return java.util.Arrays.hashCode(bytes); }
        @Override public String toString() { return "\"" + new String(bytes, StandardCharsets.UTF_8) + "\""; }
    }

    /** Every child must hold; at least two children, none ANY. */
    public record And(List<Node> kids) implements Node {
        @Override public String toString() { return "AND" + kids; }
    }

    /** One child must hold; at least two children, none ANY. */
    public record Or(List<Node> kids) implements Node {
        @Override public String toString() { return "OR" + kids; }
    }

    public static final Node ANY = new Any();

    private final Node root;
    private final boolean ignoreCase;

    private GrepQueryTree(Node root, boolean ignoreCase) {
        this.root = root;
        this.ignoreCase = ignoreCase;
    }

    public Node root() { return root; }
    /** True when every literal is matched ASCII-case-insensitively. */
    public boolean ignoreCase() { return ignoreCase; }
    /** False when the tree restricts nothing: the index cannot help and the source is scanned. */
    public boolean usable() { return !(root instanceof Any); }

    /** The tree of a plain literal ({@code --fixed}); ANY under 3 bytes, with surrogates, or non-ASCII with ignore case (as before 3025). */
    public static GrepQueryTree ofLiteral(String literal, boolean ignoreCase) {
        if (!noSurrogates(literal) || (ignoreCase && !isAscii(literal))) return new GrepQueryTree(ANY, ignoreCase);
        return new GrepQueryTree(lit(literal), ignoreCase);
    }

    /** The tree of raw literal bytes, as the pre-3025 API took them. */
    public static GrepQueryTree ofBytes(byte[] literal, boolean ignoreCase) {
        return new GrepQueryTree(literal == null || literal.length < 3 ? ANY : new Lit(literal.clone()), ignoreCase);
    }

    /** Distinct grams over all literals of the tree, as the index is asked for them (folded to lower case with ignore case). */
    public int gramCount() {
        Set<Integer> s = new TreeSet<>();
        collectGrams(root, s);
        return s.size();
    }

    private void collectGrams(Node n, Set<Integer> out) {
        if (n instanceof Lit l) for (int g : GrepGrams.queryGrams(l.raw(), ignoreCase)) out.add(g);
        else if (n instanceof And a) for (Node k : a.kids()) collectGrams(k, out);
        else if (n instanceof Or o) for (Node k : o.kids()) collectGrams(k, out);
    }

    /** Evaluates the tree on a document given by the predicate "document contains this gram". Used by the property test and as reference. */
    public boolean matches(IntPredicate hasGram) {
        return eval(root, hasGram);
    }

    private boolean eval(Node n, IntPredicate has) {
        if (n instanceof Lit l) {
            for (int g : GrepGrams.queryGrams(l.raw(), ignoreCase)) {
                if (!ignoreCase) { if (!has.test(g)) return false; continue; }
                boolean any = false;
                for (int v : GrepGrams.variants(g)) if (has.test(v)) { any = true; break; }
                if (!any) return false;
            }
            return true;
        }
        if (n instanceof And a) { for (Node k : a.kids()) if (!eval(k, has)) return false; return true; }
        if (n instanceof Or o) { for (Node k : o.kids()) if (eval(k, has)) return true; return false; }
        return true;
    }

    @Override public String toString() { return (ignoreCase ? "(?i)" : "") + root; }

    // ---------------------------------------------------------------- extraction

    /**
     * Builds the tree of a (non-fixed) regex. Never throws: anything not understood, including a parser failure, gives ANY.
     * {@code ignoreCase} is the {@code --ignore_case} option; a {@code (?i)} inside the regex turns it on as well.
     */
    public static GrepQueryTree extract(String regex, boolean ignoreCase) {
        boolean ci = ignoreCase || mentionsIgnoreCaseFlag(regex);
        try {
            if (regex.contains("\\Q") || regex.contains("\\E") || !noSurrogates(regex)) return new GrepQueryTree(ANY, ci);
            Parser p = new Parser(regex, ci);
            Info i = p.alt();
            if (p.pos != regex.length()) return new GrepQueryTree(ANY, ci); // unbalanced: cannot happen for a compiled regex
            return new GrepQueryTree(i.tree, ci);
        } catch (RuntimeException | StackOverflowError e) {
            return new GrepQueryTree(ANY, ci);
        }
    }

    /** True when some {@code (?flags} group lists {@code i}: the tree is then evaluated case-insensitively everywhere (weaker, so safe). */
    private static boolean mentionsIgnoreCaseFlag(String re) {
        for (int k = 0; k < re.length(); k++) {
            char c = re.charAt(k);
            if (c == '\\') { k++; continue; }
            if (c == '(' && k + 1 < re.length() && re.charAt(k + 1) == '?') {
                for (int j = k + 2; j < re.length() && (Character.isLetter(re.charAt(j)) || re.charAt(j) == '-'); j++) {
                    if (re.charAt(j) == 'i' || re.charAt(j) == 'I') return true;
                }
            }
        }
        return false;
    }

    private static final class Bail extends RuntimeException {
        Bail() { super(null, null, false, false); }
    }

    /**
     * Result for a sub-expression: {@code exact} is a set of strings that contains every possible match (null when unknown or too
     * many); {@code tree} is implied by every match. {@code open}: the strings are only a prefix of the match ({@code x+}), so the
     * literal run ends after them.
     */
    private record Info(Set<String> exact, Node tree, boolean open) {
        Info(Set<String> exact, Node tree) { this(exact, tree, false); }
    }

    private static final Info UNKNOWN = new Info(null, ANY);
    private static final Info ZERO_WIDTH = new Info(Set.of(""), ANY);

    private static final class Parser {
        final String re;
        final boolean ci;
        int pos = 0;

        Parser(String re, boolean ci) { this.re = re; this.ci = ci; }

        boolean more() { return pos < re.length(); }
        char peek() { return re.charAt(pos); }

        /** Alternation up to the closing parenthesis or the end. */
        Info alt() {
            List<Info> branches = new ArrayList<>();
            branches.add(concat());
            while (more() && peek() == '|') {
                pos++;
                branches.add(concat());
            }
            if (branches.size() == 1) return branches.get(0);
            Set<String> union = new LinkedHashSet<>();
            boolean allExact = true;
            List<Node> trees = new ArrayList<>();
            for (Info b : branches) {
                trees.add(b.tree);
                if (b.exact == null) allExact = false;
                else union.addAll(b.exact);
            }
            if (allExact && union.size() <= MAX_SET) return new Info(union, treeOf(union));
            return new Info(null, or(trees));
        }

        Info concat() {
            Set<String> cur = Set.of("");
            List<Node> parts = new ArrayList<>();
            boolean flushed = false;
            while (more() && peek() != '|' && peek() != ')') {
                Info it = quantified(atom());
                if (it.exact != null) {
                    Set<String> c = cross(cur, it.exact);
                    if (c != null) {
                        cur = c;
                        if (it.open) { parts.add(treeOf(cur)); flushed = true; cur = Set.of(""); }
                        continue;
                    }
                    parts.add(treeOf(cur));
                    flushed = true;
                    cur = it.exact;
                    if (it.open) { parts.add(treeOf(cur)); cur = Set.of(""); }
                } else {
                    parts.add(treeOf(cur));
                    parts.add(it.tree);
                    flushed = true;
                    cur = Set.of("");
                }
            }
            parts.add(treeOf(cur));
            return new Info(flushed ? null : cur, and(parts));
        }

        Info atom() {
            char c = peek();
            switch (c) {
                case '(': return group();
                case '[': return charClass();
                case '\\': return escape();
                case '.': pos++; return UNKNOWN;
                case '^': case '$': pos++; return ZERO_WIDTH;
                case '*': case '+': case '?': case '{': throw new Bail(); // a quantifier without an atom: not for us
                default: pos++; return single(c);
            }
        }

        Info single(int cp) {
            if (cp >= 0xd800 && cp <= 0xdfff) throw new Bail();
            if (ci && cp > 0x7f) return UNKNOWN;
            return new Info(Set.of(String.valueOf((char) cp)), ANY);
        }

        Info group() {
            pos++; // (
            boolean zeroWidth = false;
            if (more() && peek() == '?') {
                pos++;
                if (!more()) throw new Bail();
                char k = peek();
                if (k == ':' || k == '>') pos++;
                else if (k == '=' || k == '!') { pos++; zeroWidth = true; }
                else if (k == '<') {
                    pos++;
                    if (!more()) throw new Bail();
                    if (peek() == '=' || peek() == '!') { pos++; zeroWidth = true; }
                    else { // named group (?<name>
                        int close = re.indexOf('>', pos);
                        if (close < 0) throw new Bail();
                        pos = close + 1;
                    }
                } else {
                    // inline flags: only "i" is understood; (?i) toggles nothing for us, (?i:X) is a plain group
                    int j = pos;
                    while (j < re.length() && re.charAt(j) != ')' && re.charAt(j) != ':') j++;
                    if (j >= re.length() || !re.substring(pos, j).equals("i")) throw new Bail();
                    pos = j + 1;
                    if (re.charAt(j) == ')') return ZERO_WIDTH;
                }
            }
            Info in = alt();
            if (!more() || peek() != ')') throw new Bail();
            pos++;
            return zeroWidth ? ZERO_WIDTH : in;
        }

        Info escape() {
            pos++; // backslash
            if (!more()) throw new Bail();
            char d = re.charAt(pos++);
            switch (d) {
                case 't': return single('\t');
                case 'n': return single('\n');
                case 'r': return single('\r');
                case 'f': return single('\f');
                case 'a': return single(7);
                case 'e': return single(27);
                case 'b': case 'B': case 'A': case 'G': case 'Z': case 'z':
                    if (more() && peek() == '{') throw new Bail(); // \b{g}
                    return ZERO_WIDTH;
                case 'x': {
                    if (more() && peek() == '{') { skipTo('}'); return UNKNOWN; }
                    return single(hex(2));
                }
                case 'u': return single(hex(4));
                case '0': {
                    int n = 0;
                    while (n < 3 && more() && peek() >= '0' && peek() <= '7') { pos++; n++; }
                    return UNKNOWN;
                }
                case 'p': case 'P': case 'N':
                    if (more() && peek() == '{') skipTo('}'); else if (d != 'N') pos++;
                    return UNKNOWN;
                case 'k':
                    if (more() && peek() == '<') { skipTo('>'); return UNKNOWN; }
                    throw new Bail();
                case 'c': pos++; return UNKNOWN;
                case 'Q': case 'E': throw new Bail();
                default:
                    if (d >= '1' && d <= '9') { // back reference: swallow every following digit (over-consuming only weakens)
                        while (more() && Character.isDigit(peek())) pos++;
                        return UNKNOWN;
                    }
                    if (Character.isLetterOrDigit(d)) return UNKNOWN; // \d \w \s \h \R ... : a class, not a literal
                    return single(d);
            }
        }

        void skipTo(char end) {
            int close = re.indexOf(end, pos);
            if (close < 0) throw new Bail();
            pos = close + 1;
        }

        int hex(int digits) {
            if (pos + digits > re.length()) throw new Bail();
            int v = 0;
            for (int k = 0; k < digits; k++) {
                int h = Character.digit(re.charAt(pos + k), 16);
                if (h < 0) throw new Bail();
                v = v * 16 + h;
            }
            pos += digits;
            return v;
        }

        /** A bracket class: a small plain class becomes its set of characters, everything else (negated, nested, {@code &&}, {@code \w}, big) is unknown. */
        Info charClass() {
            pos++; // [
            boolean complex = false;
            if (more() && peek() == '^') { complex = true; pos++; }
            if (more() && peek() == ']') throw new Bail(); // leading ] : do not guess
            TreeSet<Integer> set = new TreeSet<>();
            long count = 0;
            while (true) {
                if (!more()) throw new Bail();
                char c = peek();
                if (c == ']') { pos++; break; }
                if (c == '[') { complex = true; skipNested(); continue; }
                if (c == '&' && pos + 1 < re.length() && re.charAt(pos + 1) == '&') { complex = true; pos += 2; continue; }
                int lo = classChar();
                if (lo < 0) { complex = true; continue; }
                int hi = lo;
                if (more() && peek() == '-' && pos + 1 < re.length() && re.charAt(pos + 1) != ']' && re.charAt(pos + 1) != '[') {
                    pos++;
                    hi = classChar();
                    if (hi < 0 || hi < lo) { complex = true; continue; }
                }
                count += hi - lo + 1;
                if (count > MAX_SET) complex = true;
                if (!complex) for (int x = lo; x <= hi; x++) set.add(x);
            }
            if (complex) return UNKNOWN;
            Set<String> out = new LinkedHashSet<>();
            for (int x : set) {
                if (x >= 0xd800 && x <= 0xdfff) throw new Bail();
                if (ci && x > 0x7f) return UNKNOWN;
                out.add(String.valueOf((char) x));
            }
            return new Info(out, treeOf(out));
        }

        /** Skips a nested {@code [...]} (balanced, with escapes). */
        void skipNested() {
            int depth = 0;
            while (more()) {
                char c = re.charAt(pos++);
                if (c == '\\') pos++;
                else if (c == '[') depth++;
                else if (c == ']' && --depth == 0) return;
            }
            throw new Bail();
        }

        /** One class member: a literal character (returned) or -1 for an escape that is not a single character. */
        int classChar() {
            char c = re.charAt(pos++);
            if (c != '\\') return c;
            if (!more()) throw new Bail();
            char d = re.charAt(pos++);
            switch (d) {
                case 't': return '\t';
                case 'n': return '\n';
                case 'r': return '\r';
                case 'f': return '\f';
                case 'a': return 7;
                case 'e': return 27;
                case 'x':
                    if (more() && peek() == '{') { skipTo('}'); return -1; }
                    return hex(2);
                case 'u': return hex(4);
                case 'Q': case 'E': throw new Bail();
                default:
                    if (Character.isLetterOrDigit(d)) return -1; // \d \w \p{..} \0.. \1 ...
                    return d;
            }
        }

        Info quantified(Info x) {
            int min, max; // max < 0: unbounded
            if (!more()) return x;
            char q = peek();
            if (q == '*') { min = 0; max = -1; pos++; }
            else if (q == '+') { min = 1; max = -1; pos++; }
            else if (q == '?') { min = 0; max = 1; pos++; }
            else if (q == '{') {
                int close = re.indexOf('}', pos);
                if (close < 0) throw new Bail();
                String body = re.substring(pos + 1, close);
                int comma = body.indexOf(',');
                try {
                    if (comma < 0) { min = Integer.parseInt(body); max = min; }
                    else {
                        min = Integer.parseInt(body.substring(0, comma));
                        String hi = body.substring(comma + 1);
                        max = hi.isEmpty() ? -1 : Integer.parseInt(hi);
                    }
                } catch (NumberFormatException e) { throw new Bail(); }
                if (min < 0 || (max >= 0 && max < min)) throw new Bail();
                pos = close + 1;
            } else return x;
            if (more() && (peek() == '?' || peek() == '+')) pos++; // lazy / possessive: same language, only fewer matches
            if (max == 0) return ZERO_WIDTH;
            if (min == 0) {
                if (max == 1 && x.exact != null) {
                    Set<String> s = new LinkedHashSet<>(x.exact);
                    s.add("");
                    if (s.size() <= MAX_SET) return new Info(s, ANY);
                }
                return UNKNOWN;
            }
            if (x.exact != null && min <= 64) { // x repeated min times; with more allowed, that is only a prefix of the match
                Set<String> s = Set.of("");
                for (int k = 0; k < min && s != null; k++) s = cross(s, x.exact);
                if (s != null) return new Info(s, treeOf(s), min != max);
            }
            return new Info(null, x.tree); // at least one repetition: the part itself is required
        }
    }

    // ---------------------------------------------------------------- tree builders

    /** Cross product of two exact sets, or null when it would exceed {@link #MAX_SET} strings. */
    private static Set<String> cross(Set<String> a, Set<String> b) {
        if ((long) a.size() * b.size() > MAX_SET) return null;
        Set<String> out = new LinkedHashSet<>();
        for (String x : a) for (String y : b) out.add(x + y);
        return out.size() <= MAX_SET ? out : null;
    }

    /** The tree of "the match is one of these strings": OR of literals; one string under 3 bytes makes it ANY. */
    private static Node treeOf(Set<String> strings) {
        List<Node> ls = new ArrayList<>();
        for (String s : strings) {
            if (lit(s) instanceof Any) return ANY;
        }
        for (String s : strings) { // a string that contains another one of the set adds nothing to the OR
            boolean redundant = false;
            for (String t : strings) if (!t.equals(s) && s.contains(t)) { redundant = true; break; }
            if (!redundant) ls.add(lit(s));
        }
        return or(ls);
    }

    private static Node lit(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        return b.length < 3 ? ANY : new Lit(b);
    }

    private static Node and(List<Node> kids) {
        List<Node> out = new ArrayList<>();
        for (Node k : kids) {
            if (k instanceof Any) continue;
            if (k instanceof And a) { for (Node c : a.kids()) if (!out.contains(c)) out.add(c); }
            else if (!out.contains(k)) out.add(k);
        }
        return out.isEmpty() ? ANY : out.size() == 1 ? out.get(0) : new And(List.copyOf(out));
    }

    private static Node or(List<Node> kids) {
        List<Node> out = new ArrayList<>();
        for (Node k : kids) {
            if (k instanceof Any) return ANY;
            if (k instanceof Or o) { for (Node c : o.kids()) if (!out.contains(c)) out.add(c); }
            else if (!out.contains(k)) out.add(k);
        }
        return out.isEmpty() ? ANY : out.size() == 1 ? out.get(0) : new Or(List.copyOf(out));
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 0x7f) return false;
        return true;
    }

    private static boolean noSurrogates(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isSurrogate(s.charAt(i))) return false;
        return true;
    }
}
