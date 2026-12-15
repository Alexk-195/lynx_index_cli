// @file_purpose Tests for FileGlob (ticket 2281): filename/path mode, leading directories, wildcards, literals, case flag, list parsing, parity with find_files glob.
// @keywords FileGlob matches parseList find_files parity case_sensitive_files glob dialect
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

public class FileGlobTest {

    @TempDir Path tempDir;

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static boolean m(String glob, String path) { return FileGlob.parse(glob).matches(path, false); }

    @Test
    void filenameModeMatchesWholeFilename() {
        assertTrue(m("*.c", "linux/drivers/net/a.c"));
        assertTrue(m("Kconfig*", "linux/init/Kconfig.debug"));
        assertFalse(m("onfig*", "linux/Kconfig"));
        assertFalse(m("*.c", "linux/a.c/readme"));   // only the filename counts
        assertTrue(m("*.c", "a.c"));
        assertTrue(m("*.c", "linux/.c"));            // '*' may be empty
    }

    @Test
    void pathModeMatchesWholePathProjectMayBeLeftOut() {
        assertTrue(m("drivers/net/*.c", "linux/drivers/net/a.c"));
        assertTrue(m("linux/drivers/net/*.c", "linux/drivers/net/a.c"));
        assertTrue(m("a/*.c", "src/a/x.c"));
        assertTrue(m("a/*.c", "a/x.c"));
        assertFalse(m("et/*.c", "linux/drivers/net/a.c"));       // must start at a '/' boundary
        // find_files semantics: any number of leading directories, not just the project name
        assertTrue(m("net/*.c", "linux/drivers/net/a.c"));
        assertFalse(m("drivers/net/*.c", "linux/drivers/net/sub/a.h"));
    }

    @Test
    void starCrossesSlashAndQuestionMatchesExactlyOneChar() {
        assertTrue(m("fs/*.c", "linux/fs/ext4/deep/x.c"));
        assertTrue(m("??.h", "linux/include/se.h"));
        assertFalse(m("??.h", "linux/include/sexy.h"));
        assertFalse(m("??.h", "linux/include/.h"));
        assertTrue(m("se??.h", "linux/include/sexy.h"));
        assertTrue(m("fs/ext?/x.c", "linux/fs/ext4/x.c"));
        assertTrue(m("fs?ext4/x.c", "linux/fs/ext4/x.c"));        // '?' also matches '/'
        assertTrue(m("*a*b*c", "xxaYYbZZc"));
        assertFalse(m("*a*b*c", "xxaYYbZZ"));
    }

    @Test
    void dotUnderscorePercentAndBackslashAreLiteral() {
        assertTrue(m("a.c", "x/a.c"));
        assertFalse(m("a.c", "x/abc"));
        assertTrue(m("sun_u*", "linux/drivers/sun_uflash.c"));
        assertFalse(m("sun_u*", "linux/lib/sunXuflash.c"));
        assertTrue(m("100%_*", "linux/lib/100%_done.txt"));
        assertFalse(m("100%_*", "linux/lib/100xy_done.txt"));
        assertTrue(m("100%*", "linux/lib/100%_done.txt"));
        assertFalse(m("100%*", "linux/lib/100xy_done.txt"));
        assertTrue(m("a\\b*", "x/a\\bc"));
        assertFalse(m("a\\b*", "x/abc"));
    }

    @Test
    void caseInsensitiveDefaultAndCaseSensitiveFlag() {
        FileGlob g = FileGlob.parse("kconfig*");
        assertTrue(g.matches("linux/Kconfig.debug", false));
        assertFalse(g.matches("linux/Kconfig.debug", true));
        assertTrue(g.matches("linux/kconfig.debug", true));
        FileGlob p = FileGlob.parse("Drivers/NET/*.C");
        assertTrue(p.matches("linux/drivers/net/a.c", false));
        assertFalse(p.matches("linux/drivers/net/a.c", true));
        assertTrue(p.matches("linux/Drivers/NET/a.C", true));
    }

    @Test
    void patternWithoutWildcardIsLiteralWholeNameMatch() {
        assertTrue(m("Kconfig", "linux/Kconfig"));
        assertTrue(m("kconfig", "linux/init/Kconfig"));
        assertFalse(m("Kconfig", "linux/init/Kconfig.debug"));   // unlike find_files, no substring mode
        assertFalse(m("onfig", "linux/Kconfig"));
        assertTrue(m("init/Kconfig", "linux/init/Kconfig"));
        assertFalse(m("init/Kconfig", "linux/init/Kconfig.debug"));
        assertFalse(FileGlob.parse("Kconfig").hasWildcard());
        assertTrue(FileGlob.parse("K*").hasWildcard());
    }

    @Test
    void parseRejectsBlankAndTrimsPattern() {
        assertThrows(IllegalArgumentException.class, () -> FileGlob.parse(null));
        assertThrows(IllegalArgumentException.class, () -> FileGlob.parse("  "));
        assertEquals("*.c", FileGlob.parse(" *.c ").pattern());
        assertFalse(FileGlob.parse("*.c").isPathMode());
        assertTrue(FileGlob.parse("a/*.c").isPathMode());
    }

    @Test
    void parseListAcceptsCommaStringAndJsonArray() {
        assertEquals(List.of("*.c", "*.h"), names(FileGlob.parseList("*.c, *.h")));
        assertEquals(List.of("Documentation/*", "*.rst"), names(FileGlob.parseList("[\"Documentation/*\",\"*.rst\"]")));
        assertEquals(List.of("*.c"), names(FileGlob.parseList("*.c")));
        assertEquals(List.of(), FileGlob.parseList(null));
        assertEquals(List.of(), FileGlob.parseList(" "));
    }

    private static List<String> names(List<FileGlob> l) { return l.stream().map(FileGlob::pattern).toList(); }

    // ---- parity with find_files' SQL glob (NodesFts) on a shared table ----

    @Test
    void sameResultsAsFindFilesGlob() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Connection conn = Database.getConnection();
        NodesFts fts = new NodesFts(conn);
        long linux = new Projects(conn).ensureProject("linux", "/tmp/linux").id();
        long other = new Projects(conn).ensureProject("other", "/tmp/other").id();
        String[] paths = {
            "linux/Kconfig", "linux/init/Kconfig.debug", "linux/drivers/net/a.c", "linux/drivers/net/b.h",
            "linux/drivers/net/sub/c.c", "linux/drivers/sun_uflash.c", "linux/include/se.h", "linux/include/sexy.h",
            "linux/lib/sunXuflash.c", "linux/lib/100%_done.txt", "linux/lib/100xy_done.txt", "linux/fs/ext4/x.c",
            "linux/fs/EXT4/Y.C", "linux/a.c/readme", "other/main.c", "other/fs/ext4/z.c"};
        for (String p : paths) {
            long id;
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO nodes(project_id, type_id, state_id, path) VALUES (?,1,1,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, p.startsWith("linux/") ? linux : other);
                ps.setString(2, p);
                ps.executeUpdate();
                try (var rs = ps.getGeneratedKeys()) { rs.next(); id = rs.getLong(1); }
            }
            fts.upsert(id, p.substring(p.lastIndexOf('/') + 1), p);
        }
        String[] globs = {"*.c", "Kconfig*", "onfig*", "??.h", "se??.h", "*?.h", "sun_u*", "100%_*", "100%*",
            "*0%_done.t?t", "drivers/net/*.c", "linux/drivers/net/*.c", "net/*.c", "et/*.c", "drivers/*.c",
            "fs/ext4/*", "fs/ext?/*.c", "linux/*", "*/ext4/*.c", "other/*", "*", "*/*", "a.c/*", "*.C", "LINUX/FS/*"};
        for (String g : globs) {
            List<String> sql = new ArrayList<>();
            for (NodesFts.Entry e : fts.search(g, null, 1000)) sql.add(e.path());
            TreeSet<String> expected = new TreeSet<>(sql);
            TreeSet<String> actual = new TreeSet<>();
            FileGlob fg = FileGlob.parse(g);
            for (String p : paths) if (fg.matches(p, false)) actual.add(p);
            assertEquals(expected, actual, "glob " + g);
        }
    }
}
