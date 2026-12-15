// @file_purpose Tests for FileGlobPushdown (ticket 2281): each pushdown rule, OR of includes, per-source path expansion, null when unsafe, exact-only excludes, escaping, soundness property.
// @keywords FileGlobPushdown includeClause excludeClause STARTS WITH ext filename path soundness property evaluator escaping
import lynxindex.*;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

public class FileGlobPushdownTest {

    private static final List<String> SRC = List.of("linux", "mylib");

    /** STARTS WITH rule on (off by default until verified on Meilisearch), path-prefix rule off (the default). */
    private static String inc(String globs) {
        return FileGlobPushdown.includeClause(FileGlob.parseList(globs), SRC, true, false);
    }
    private static String incAll(String globs) {
        return FileGlobPushdown.includeClause(FileGlob.parseList(globs), SRC, true, true);
    }
    private static String exc(String globs) { return FileGlobPushdown.excludeClause(FileGlob.parseList(globs), SRC); }
    private static String excAll(String globs) {
        return FileGlobPushdown.excludeClause(FileGlob.parseList(globs), SRC, false, true);
    }

    // ---- include rules ----

    @Test
    void literalExtensionSuffixPushesExt() {
        assertEquals("ext = \".c\"", inc("*.c"));
        assertEquals("ext = \".h\"", inc("foo*.h"));
        assertEquals("ext = \".h\"", inc("a?b*.h"));
        assertEquals("ext = \".gz\"", inc("*.tar.gz"));       // last dot segment is a superset
        assertEquals("ext = \".c\"", inc("fs/ext4/*.c"));      // path pattern: ext still safe
        assertEquals("ext = \".c\"", inc("fs/*/x.c"));
    }

    @Test
    void literalPrefixPushesFilenameStartsWith() {
        assertEquals("filename STARTS WITH \"Kconfig\"", inc("Kconfig*"));
        assertEquals("filename STARTS WITH \"sun_u\"", inc("sun_u*x"));
        assertEquals("filename STARTS WITH \"a\"", inc("a?"));
        assertNull(inc("*Kconfig*"));
        assertNull(inc("?onfig"));
    }

    @Test
    void startsWithSwitchOffLeavesOnlyExt() {
        assertNull(FileGlobPushdown.includeClause(FileGlob.parseList("Kconfig*"), SRC, false, false));
        assertEquals("ext = \".c\"", FileGlobPushdown.includeClause(FileGlob.parseList("*.c"), SRC, false, false));
        assertEquals("filename = \"Kconfig\"",
            FileGlobPushdown.includeClause(FileGlob.parseList("Kconfig"), SRC, false, false));
    }

    @Test
    void noWildcardPushesExactFilename() {
        assertEquals("filename = \"Kconfig\"", inc("Kconfig"));
        assertEquals("filename = \"a.c\"", inc("a.c"));
    }

    @Test
    void pathPrefixExpandsPerSourceWhenEnabled() {
        assertEquals("(path STARTS WITH \"linux/fs/ext4/\" OR path STARTS WITH \"mylib/fs/ext4/\""
            + " OR path STARTS WITH \"fs/ext4/\")", incAll("fs/ext4/*.c"));
        // prefix ends at the last '/' before the first wildcard
        assertEquals("(path STARTS WITH \"linux/fs/\" OR path STARTS WITH \"mylib/fs/\" OR path STARTS WITH \"fs/\")",
            incAll("fs/ext?/x/*.c"));
        // nothing before the first wildcard: fall back to ext
        assertEquals("ext = \".c\"", incAll("*/ext4/*.c"));
        assertNull(incAll("*/ext4/*"));
        // unknown source scope disables the path rule
        assertEquals("ext = \".c\"", FileGlobPushdown.includeClause(FileGlob.parseList("fs/*.c"), List.of(), true, true));
    }

    @Test
    void pathPrefixIsOffByDefaultBecauseLeadingDirectoriesMayBeOmitted() {
        // net/*.c matches linux/drivers/net/a.c, which "linux/net/" or "net/" prefixes would drop
        assertEquals("ext = \".c\"", inc("net/*.c"));
        assertNull(inc("fs/ext4/*"));
        assertFalse(FileGlobPushdown.PATH_PREFIX_PUSHDOWN);
        assertTrue(FileGlobPushdown.STARTS_WITH_PUSHDOWN); // verified on Meilisearch 1.46 (ticket 2280)
    }

    @Test
    void severalIncludesAreOredAndOneUnsafeGlobDisablesTheClause() {
        assertEquals("(ext = \".c\" OR ext = \".h\")", inc("*.c,*.h"));
        assertEquals("ext = \".c\"", inc("*.c,*.c"));
        assertEquals("(ext = \".c\" OR filename STARTS WITH \"Kconfig\" OR filename = \"Makefile\")",
            inc("*.c,Kconfig*,Makefile"));
        assertNull(inc("*.c,*test*"));
        assertNull(inc("*"));
        assertNull(FileGlobPushdown.includeClause(List.of(), SRC));
        assertNull(FileGlobPushdown.includeClause(null, SRC));
    }

    @Test
    void dotAtTheEndOrBeforeSlashIsNotAnExtension() {
        assertNull(inc("*."));
        assertNull(inc("*.d/x"));
        assertNull(inc("*.c?"));
    }

    // ---- excludes ----

    @Test
    void excludesArePushedOnlyWhenExact() {
        assertEquals("ext != \".md\"", exc("*.md"));
        assertEquals("filename != \"Makefile\"", exc("Makefile"));
        assertEquals("ext != \".md\" AND ext != \".rst\"", exc("*.md,*.rst"));
        assertEquals("ext != \".md\"", exc("*.md,*test*"));          // inexact one is left to Java
        assertNull(exc("*test*"));
        assertNull(exc("*.tar.gz"));      // ext is only ".gz": not equivalent
        assertNull(exc("foo*.md"));
        assertNull(exc("*.m?"));
        assertNull(exc("Documentation/*")); // path rule off by default
        assertNull(FileGlobPushdown.excludeClause(List.of(), SRC));
    }

    @Test
    void pathExcludeExpandsPerSourceWhenEnabled() {
        assertEquals("NOT path STARTS WITH \"linux/Documentation/\" AND NOT path STARTS WITH \"mylib/Documentation/\""
            + " AND NOT path STARTS WITH \"Documentation/\"", excAll("Documentation/*"));
        assertNull(excAll("Documentation/*.rst"));
        assertNull(excAll("Doc*/x/*"));
        assertEquals("ext != \".md\" AND NOT path STARTS WITH \"linux/Documentation/\""
            + " AND NOT path STARTS WITH \"mylib/Documentation/\" AND NOT path STARTS WITH \"Documentation/\"",
            excAll("*.md,Documentation/*"));
    }

    @Test
    void caseSensitiveFilesNeverPushExcludes() {
        assertNull(FileGlobPushdown.excludeClause(FileGlob.parseList("*.md"), SRC, true, true));
    }

    // ---- escaping ----

    @Test
    void quotesAndBackslashesAreEscaped() {
        assertEquals("filename = \"a\\\"b\"", inc("a\"b"));
        assertEquals("filename STARTS WITH \"a\\\\b\"", FileGlobPushdown.includeClause(
            List.of(FileGlob.parse("a\\b*")), SRC, true, false));
        assertEquals("(path STARTS WITH \"we\\\"ird/d\\\"ir/\" OR path STARTS WITH \"d\\\"ir/\")",
            FileGlobPushdown.includeClause(List.of(FileGlob.parse("d\"ir/*")), List.of("we\"ird"), true, true));
    }

    // ---- soundness property ----

    private static final String[] PATHS = {
        "linux/Kconfig", "linux/init/Kconfig.debug", "linux/drivers/net/a.c", "linux/drivers/net/b.h",
        "linux/drivers/net/sub/deep/c.c", "linux/fs/ext4/x.c", "linux/fs/EXT4/Y.C", "linux/fs/ext4/readme.md",
        "linux/Documentation/a.rst", "linux/Documentation/sub/b.md", "linux/lib/sun_uflash.c", "linux/lib/100%_done.txt",
        "linux/include/se.h", "linux/include/sexy.h", "linux/Makefile", "linux/a.tar.gz", "linux/.c", "linux/noext",
        "mylib/main.c", "mylib/fs/ext4/z.c", "mylib/Documentation/q.md", "mylib/src/test_main.c", "mylib/README"};
    private static final String[] GLOBS = {
        "*.c", "*.h", "Kconfig*", "Makefile", "makefile", "*.tar.gz", "*.md", "*test*", "*", "??.h", "se??.h", "sun_u*",
        "100%*", "fs/ext4/*.c", "fs/ext4/*", "linux/fs/ext4/*", "mylib/main.c", "net/*.c", "drivers/net/*.c",
        "drivers/*", "Documentation/*", "linux/Documentation/*", "*/ext4/*.c", "fs/*/x.c", "src/test*", "README", "*.C",
        "a.c", "Doc*/*.md", "*.m?"};

    @Test
    void everyMatchedPathSatisfiesTheIncludeClause() {
        for (boolean cs : new boolean[] {false, true}) {
            for (String g : GLOBS) {
                FileGlob glob = FileGlob.parse(g);
                for (boolean startsWith : new boolean[] {false, true}) {
                    String clause = FileGlobPushdown.includeClause(List.of(glob), SRC, startsWith, false);
                    for (String p : PATHS) {
                        if (glob.matches(p, cs)) {
                            assertTrue(clause == null || eval(clause, p), "glob " + g + " cs=" + cs + " path " + p + " clause " + clause);
                        }
                    }
                }
            }
        }
        // two globs ORed: a path matching either must satisfy the combined clause
        for (String p : PATHS) {
            FileGlob a = FileGlob.parse("*.c"), b = FileGlob.parse("Kconfig*");
            String clause = FileGlobPushdown.includeClause(List.of(a, b), SRC, true, false);
            if (a.matches(p, false) || b.matches(p, false)) assertTrue(eval(clause, p), p);
        }
    }

    @Test
    void pathPrefixRuleIsSoundForProjectAnchoredMatches() {
        // sound when the glob (with leading directories omitted only as the project name) matches
        for (String g : new String[] {"fs/ext4/*.c", "fs/ext4/*", "linux/fs/ext4/*", "mylib/main.c", "Documentation/*",
                "linux/Documentation/*", "drivers/net/*.c", "fs/*/x.c"}) {
            FileGlob glob = FileGlob.parse(g);
            String clause = FileGlobPushdown.includeClause(List.of(glob), SRC, true, true);
            for (String p : PATHS) {
                String rest = p.substring(p.indexOf('/') + 1);
                boolean anchored = glob.matches(p, false) && (glob.matches(rest, false) || glob.matches(p, false)
                    && FileGlob.parse(g).pattern().startsWith(p.substring(0, p.indexOf('/') + 1).toLowerCase()));
                if (anchored) assertTrue(clause == null || eval(clause, p), g + " " + p + " " + clause);
            }
        }
        // documented counterexample of the spec rule under find_files semantics
        String clause = FileGlobPushdown.includeClause(List.of(FileGlob.parse("net/*.c")), SRC, true, true);
        assertFalse(eval(clause, "linux/drivers/net/a.c"));
        assertTrue(FileGlob.parse("net/*.c").matches("linux/drivers/net/a.c", false));
    }

    @Test
    void excludeClauseNeverKeepsAMatchedPath() {
        for (String g : GLOBS) {
            FileGlob glob = FileGlob.parse(g);
            for (boolean pathRule : new boolean[] {false, true}) {
                String clause = FileGlobPushdown.excludeClause(List.of(glob), SRC, false, pathRule);
                if (clause == null) continue;
                for (String p : PATHS) {
                    // exact: clause rejects the path <=> glob matches (restricted to in-scope sources)
                    if (glob.matches(p, false)) assertFalse(eval(clause, p), g + " " + p + " " + clause);
                }
            }
        }
        // ... and exact in the other direction for the non-path rules
        for (String g : new String[] {"*.md", "Makefile", "*.rst"}) {
            FileGlob glob = FileGlob.parse(g);
            String clause = FileGlobPushdown.excludeClause(List.of(glob), SRC);
            for (String p : PATHS) assertEquals(!glob.matches(p, false), eval(clause, p), g + " " + p);
        }
    }

    // ---- tiny evaluator for the generated fragments (case-insensitive Meilisearch semantics) ----

    private static final Pattern ATOM = Pattern.compile(
        "^(NOT )?(ext|filename|path)( = | != | STARTS WITH )\"((?:[^\"\\\\]|\\\\.)*)\"$");

    private static boolean eval(String clause, String path) {
        String c = clause.trim();
        if (c.startsWith("(") && c.endsWith(")")) c = c.substring(1, c.length() - 1);
        if (c.contains(" OR ")) {
            for (String t : c.split(" OR ")) if (eval(t, path)) return true;
            return false;
        }
        for (String t : c.split(" AND ")) if (!atom(t.trim(), path)) return false;
        return true;
    }

    private static boolean atom(String a, String path) {
        Matcher m = ATOM.matcher(a);
        assertTrue(m.matches(), "unparsable atom: " + a);
        String value = m.group(4).replace("\\\"", "\"").replace("\\\\", "\\").toLowerCase();
        String filename = path.substring(path.lastIndexOf('/') + 1).toLowerCase();
        String field = switch (m.group(2)) {
            case "ext" -> filename.contains(".") ? filename.substring(filename.lastIndexOf('.')) : "";
            case "filename" -> filename;
            default -> path.toLowerCase();
        };
        boolean r = switch (m.group(3).trim()) {
            case "=" -> field.equals(value);
            case "!=" -> !field.equals(value);
            default -> field.startsWith(value);
        };
        return m.group(1) != null ? !r : r;
    }
}
