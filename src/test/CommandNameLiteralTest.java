// @file_purpose Literal scan (ticket 3059): a Java string literal in src/lynxindex that names a command must use the generated constant PN.<entity>, so a rename (public_name) cannot leave a stale name in an output text
// @keywords CommandNameLiteralTest PN public name command name string literal scan allowlist name_refs.py rename leak ticket 3054 3059 constant folding
import static org.junit.jupiter.api.Assertions.*;

import lynxindex.PN;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;

/**
 * Fails when a string literal in {@code src/lynxindex} contains a command name that {@code scripts/name_refs.py java}
 * classifies AUTO (a name with {@code _}, call form {@code name(}, command position) or REVIEW (backticks, after
 * use/run/see, in a list next to such a name). Write {@code "Next: " + PN.read_file_lines + "(uid)"} instead: javac folds
 * the constant, the output is the same today and follows a rename of the public name. One-word names in plain prose
 * (search, count, status ...) are left alone by design. The rules are a port of {@code scripts/name_refs.py}
 * (comments are ignored, the generated parts of the command classes and the generated files are skipped).
 * Pure file test: no database, no Meilisearch; runs from the project root.
 */
class CommandNameLiteralTest {

    /**
     * Literals that stay as they are: file base name + "|" + the literal as written in the source, with the reason.
     * The names here are keys (log category, evaluation mode value), not text that a user reads.
     */
    private static final Map<String, String> ALLOWED = Map.of(
        "AddGitRepoCommand.java|\"add_git_repo\"", "logger category of the command (Log.get), not shown to the user");

    /** Files that are generated or hold the names themselves. */
    private static final Set<String> GENERATED = Set.of("PN.java", "McpToolRegistrar.java", "CommandRegistrar.java", "LynxIndexConfiguration.java");

    private static final Pattern JAVA_LIT = Pattern.compile("\"(?:[^\"\\\\\\n]++|\\\\.)*+\"");
    private static final Pattern CHAR_LIT = Pattern.compile("'(?:[^'\\\\\\n]++|\\\\.)*+'");
    private static final Pattern CUE = Pattern.compile("(?:\\b(?:use|via|with|call|run|see|then|Use|Via|With|Call|Run|See|Then)\\s+)$");
    private static final Pattern CMDPOS = Pattern.compile("(?:\\./run\\.sh run\\s+|lynx_index\\s+|^\\s*>\\s*)$");
    /** Leave-it-to-the-reader forms added by ticket 3055: a name in quotes, with a flag or after "Next:" / "with:" / "try". */
    private static final Pattern CUE2 = Pattern.compile("\\b(?:Next|with|try|Try|Hint):?\\s+$");
    private static final Pattern FLAG_USE = Pattern.compile("^ --[A-Za-z]");
    private static final Pattern QUOTE_AFTER = Pattern.compile("^['\"]");
    private static final Pattern ARROW = Pattern.compile("(?:->|\u2192)\\s*$");
    private static final Pattern MODE_BEFORE = Pattern.compile("--mode\\s+$");
    private static final Pattern FLAG_AFTER = Pattern.compile("^[.-][A-Za-z]");

    static Pattern nameRe;
    private static Pattern listBefore;
    private static Pattern anyBefore;
    private static Pattern anyAfter;
    private static Pattern listAfter;

    @BeforeAll
    static void names() throws Exception {
        init();
    }

    /** Builds the name patterns from the PN fields (idempotent; also used by InternalNameLeakTest, ticket 3055). */
    static synchronized void init() {
        if (nameRe != null) return;
        List<String> entities = new ArrayList<>();
        for (Field f : PN.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class && !f.isSynthetic()) entities.add(f.getName());
        }
        assertTrue(entities.size() > 20, "PN lists the command entities: " + entities);
        List<String> byLength = entities.stream().sorted(Comparator.comparingInt(String::length).reversed()).toList();
        nameRe = Pattern.compile("(?<![\\w./\\\\$@-])(" + String.join("|", byLength) + ")(?!\\w)");
        String auto = entities.stream().filter(n -> n.contains("_")).sorted(Comparator.comparingInt(String::length).reversed())
            .collect(Collectors.joining("|"));
        listBefore = Pattern.compile("(?<![\\w])(?:" + auto + ")[`\"')]*\\s*(?:,|,? and|,? or|/)\\s*[`\"(]*$");
        String any = String.join("|", byLength);
        anyBefore = Pattern.compile("(?<![\\w])(?:" + any + ")[`\"')]*\\s+(?:or|and)\\s+[`\"(']*$");
        anyAfter = Pattern.compile("^[`\"')]*\\s+(?:or|and)\\s+[`\"(']*(?:" + any + ")(?!\\w)");
        listAfter = Pattern.compile("[`\"')]*\\s*(?:,|,? and|,? or|/)\\s*[`\"(]*(?:" + auto + ")(?!\\w)");
    }

    // ---- the scan ----

    record Finding(String file, int line, String literal, String entity, String kind) {
        @Override public String toString() {
            return file + ":" + line + ": " + literal + " names the command " + entity + " (" + kind + "): use PN." + entity;
        }
    }

    /** AUTO, REVIEW, WORD or SKIP: same rules as classify() in scripts/name_refs.py. */
    static String classify(String text, Matcher m) {
        String n = m.group(1);
        int s = m.start(1), e = m.end(1);
        String after = text.substring(e, Math.min(text.length(), e + 2));
        if (after.startsWith("=") || after.startsWith("/") || FLAG_AFTER.matcher(after).find()) return "SKIP";
        if (text.startsWith("(*)", e) || MODE_BEFORE.matcher(text.substring(Math.max(0, s - 8), s)).find() || text.startsWith(" mode", e)) {
            return "SKIP";
        }
        if (n.contains("_") || after.startsWith("(")) return "AUTO";
        String before = text.substring(text.lastIndexOf('\n', s - 1) + 1, s);
        if (CMDPOS.matcher(before).find()) return "AUTO";
        if ((s > 0 && text.charAt(s - 1) == '`' && e < text.length() && text.charAt(e) == '`') || CUE.matcher(before).find()) return "REVIEW";
        if (listBefore.matcher(text.substring(Math.max(0, s - 60), s)).find()) return "REVIEW";
        Matcher la = listAfter.matcher(text);
        la.region(e, text.length());
        if (la.lookingAt()) return "REVIEW";
        String rest = text.substring(e, Math.min(text.length(), e + 4));
        if (FLAG_USE.matcher(rest).find() || (s > 1 && e < text.length() - 1 && (text.charAt(s - 1) == '\'' || text.charAt(s - 1) == '"') && QUOTE_AFTER.matcher(rest).find())
            || CUE2.matcher(before).find() || ARROW.matcher(before).find() || text.startsWith("->", e) || text.startsWith("\u2192", e)) return "REVIEW";
        if (anyBefore.matcher(text.substring(Math.max(0, s - 60), s)).find()) return "REVIEW";
        Matcher aa = anyAfter.matcher(text);
        aa.region(e, text.length());
        if (aa.lookingAt()) return "REVIEW";
        return "WORD";
    }

    /** The source with comments replaced by blanks (same length, newlines kept), so offsets stay valid. */
    static String maskComments(String src) {
        char[] out = src.toCharArray();
        int i = 0, n = src.length();
        while (i < n) {
            if (src.startsWith("//", i)) {
                int j = src.indexOf('\n', i);
                j = j < 0 ? n : j;
                Arrays.fill(out, i, j, ' ');
                i = j;
            } else if (src.startsWith("/*", i)) {
                int j = src.indexOf("*/", i + 2);
                j = j < 0 ? n : j + 2;
                for (int k = i; k < j; k++) if (src.charAt(k) != '\n') out[k] = ' ';
                i = j;
            } else if (src.startsWith("\"\"\"", i)) {
                int j = src.indexOf("\"\"\"", i + 3);
                i = j < 0 ? n : j + 3;
            } else if (src.charAt(i) == '"') {
                Matcher m = JAVA_LIT.matcher(src).region(i, n);
                i = m.lookingAt() ? m.end() : i + 1;
            } else if (src.charAt(i) == '\'') {
                Matcher m = CHAR_LIT.matcher(src).region(i, n);
                i = m.lookingAt() ? m.end() : i + 1;
            } else {
                i++;
            }
        }
        return new String(out);
    }

    /** Line numbers (1-based) of the generated parts of a commands/*Command.java (outside the manual //--jtl-- sections). */
    static Set<Integer> generatedLines(String path, String src) {
        Set<Integer> gen = new HashSet<>();
        if (!path.contains("/commands/") || !src.contains("//--jtl--")) return gen;
        boolean manual = false;
        int k = 0;
        for (String line : src.split("\n", -1)) {
            k++;
            if (line.contains("//--jtl--") && line.contains("--begin--")) manual = true;
            else if (line.contains("//--jtl--") && line.contains("--end--")) manual = false;
            else if (!manual) gen.add(k);
        }
        return gen;
    }

    /** Findings of one source file ({@code path} with '/' separators). */
    static List<Finding> scan(String path, String raw) {
        return scan(path, raw, false);
    }

    /**
     * Like {@link #scan(String, String)}. With {@code generatedToo} the generated files and the generated parts of the
     * command classes are scanned as well (InternalNameLeakTest: output of a trial generation); a literal that is exactly
     * one entity name is then a key (a {@code case} label, the internal name) and is skipped.
     */
    static List<Finding> scan(String path, String raw, boolean generatedToo) {
        return scan(path, raw, generatedToo, lit -> false);
    }

    /** Like {@link #scan(String, String, boolean)}; a literal for which {@code allowed} is true is skipped. */
    static List<Finding> scan(String path, String raw, boolean generatedToo, java.util.function.Predicate<String> allowed) {
        init();
        String base = path.substring(path.lastIndexOf('/') + 1);
        List<Finding> found = new ArrayList<>();
        if (!generatedToo && GENERATED.contains(base)) return found;
        Set<Integer> gen = generatedToo ? Set.of() : generatedLines(path, raw);
        String masked = maskComments(raw);
        int i = 0, n = masked.length();
        while (i < n) {
            int start = i, end;
            if (masked.startsWith("\"\"\"", i)) {
                int j = masked.indexOf("\"\"\"", i + 3);
                end = j < 0 ? n : j + 3;
            } else if (masked.charAt(i) == '"') {
                Matcher m = JAVA_LIT.matcher(masked).region(i, n);
                if (!m.lookingAt()) { i++; continue; }
                end = m.end();
            } else if (masked.charAt(i) == '\'') {
                Matcher m = CHAR_LIT.matcher(masked).region(i, n);
                i = m.lookingAt() ? m.end() : i + 1;
                continue;
            } else {
                i++;
                continue;
            }
            i = end;
            String lit = raw.substring(start, end);
            int line = 1;
            for (int k = 0; k < start; k++) if (raw.charAt(k) == '\n') line++;
            if (gen.contains(line) || ALLOWED.containsKey(base + "|" + lit)) continue;
            if (allowed.test(lit)) continue;
            if (generatedToo && lit.length() > 2 && nameRe.matcher(lit.substring(1, lit.length() - 1)).matches()) continue;   // a key
            Matcher m = nameRe.matcher(lit);
            while (m.find()) {
                String kind = classify(lit, m);
                if (kind.equals("AUTO") || kind.equals("REVIEW")) {
                    String shown = lit.length() > 90 ? lit.substring(0, 90) + "...\"" : lit;
                    found.add(new Finding(path, line, shown, m.group(1), kind));
                    break;
                }
            }
        }
        return found;
    }

    // ---- tests ----

    @Test
    void javaLiterals_nameCommandsOnlyThroughPN() throws IOException {
        Path root = Path.of("src/lynxindex");
        assertTrue(Files.isDirectory(root), "run from the project root");
        List<Finding> all = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                all.addAll(scan(p.toString().replace('\\', '/'), Files.readString(p)));
            }
        }
        assertTrue(all.isEmpty(), "string literals name a command: write them with PN.<entity> (e.g. \"Next: \" + PN.read_file_lines + \"(uid)\"), "
            + "or, for a key that no user reads, add the literal to ALLOWED with a reason:\n"
            + all.stream().map(Finding::toString).collect(Collectors.joining("\n")));
    }

    @Test
    void allowlist_entriesStillMatchALiteral() throws IOException {
        Map<String, String> sources = new HashMap<>();
        try (Stream<Path> s = Files.walk(Path.of("src/lynxindex"))) {
            for (Path p : s.filter(f -> f.toString().endsWith(".java")).toList()) {
                sources.merge(p.getFileName().toString(), Files.readString(p), String::concat);
            }
        }
        for (String key : ALLOWED.keySet()) {
            int bar = key.indexOf('|');
            String text = sources.get(key.substring(0, bar));
            assertNotNull(text, "allowlist entry names a missing file: " + key);
            assertTrue(text.contains(key.substring(bar + 1)), "stale allowlist entry (literal no longer in the file): " + key);
        }
    }

    @Test
    void scan_flagsAnInjectedLiteral() {
        String src = "package lynxindex;\nclass X {\n  String a = \"Next: read_file_lines(uid)\";\n}\n";
        List<Finding> f = scan("src/lynxindex/X.java", src);
        assertEquals(1, f.size(), f.toString());
        assertEquals(3, f.get(0).line());
        assertEquals("read_file_lines", f.get(0).entity());
        assertTrue(f.get(0).toString().contains("use PN.read_file_lines"), f.get(0).toString());
    }

    @Test
    void scan_flagsReviewForms() {
        assertEquals(1, scan("src/lynxindex/X.java", "class X { String a = \"then run refresh again\"; }").size());
        assertEquals(1, scan("src/lynxindex/X.java", "class X { String a = \"use `grep` here\"; }").size());
        assertEquals(1, scan("src/lynxindex/X.java", "class X { String a = \"./run.sh run reindex --source x\"; }").size());
    }

    @Test
    void scan_acceptsPNComments_wordsAndFlags() {
        String src = String.join("\n",
            "class X {",
            "  // Next: read_file_lines(uid) in a comment",
            "  /** see {@code find_files(name)} */",
            "  String a = \"Next: \" + PN.read_file_lines + \"(uid)\";",
            "  String b = \"search for the count of status\";",
            "  String d = \"docs/read_file_lines.md and count=true and read_file_lines.txt\";",
            "  String e = \"select count(*) from chunks\";",
            "}");
        assertEquals(List.of(), scan("src/lynxindex/X.java", src));
    }

    @Test
    void scan_skipsGeneratedFilesAndGeneratedPartsOfCommandClasses() {
        String lit = "class X { String a = \"Next: read_file_lines(uid)\"; }";
        assertEquals(List.of(), scan("src/lynxindex/PN.java", lit));
        String cmd = String.join("\n",
            "class C {",
            "  String generated = \"Use read_file_lines(uid)\";",
            "//--jtl--helpers--begin--",
            "  String manual = \"Use read_file_lines(uid)\";",
            "//--jtl--helpers--end--",
            "}");
        List<Finding> f = scan("src/lynxindex/commands/C.java", cmd);
        assertEquals(1, f.size(), f.toString());
        assertEquals(4, f.get(0).line());
    }

    @Test
    void scan_readsTextBlocks() {
        String src = "class X { String a = \"\"\"\n  Use read_file_lines(uid)\n  \"\"\"; }";
        assertEquals(1, scan("src/lynxindex/X.java", src).size());
    }
}
