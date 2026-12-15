// @file_purpose Tests for grep --ext (ticket 2960): extension filter like search, two sources, count, no match, files opened, byte-identical output without ext, profile default false
// @keywords GrepExtTest grep ext extension filter NodeItemIterator fileExt count profile default false files opened source
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class GrepExtTest {

    @TempDir
    Path tempDir;

    private Path dirA, dirB;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        dirA = tempDir.resolve("a");
        dirB = tempDir.resolve("b");
        Files.createDirectories(dirA);
        Files.createDirectories(dirB);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        write(dirA, "one.c", "int needle_token = 1;\n");
        write(dirA, "two.py", "needle_token = 2\n");
        write(dirA, "Three.C", "int needle_token = 3;\n");
        write(dirA, "noext", "needle_token plain\n");
        write(dirA, ".needle_dot", "needle_token dotfile\n");
        write(dirB, "four.c", "int needle_token = 4;\n");
        write(dirB, "five.txt", "needle_token five\n");
        run("refresh", "--dir", dirA.toString(), "--source", "srca");
        run("refresh", "--dir", dirB.toString(), "--source", "srcb");
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private static void write(Path dir, String name, String content) throws Exception {
        Files.writeString(dir.resolve(name), content);
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static int filesOpened(String out) {
        Matcher m = Pattern.compile("files listed / opened\\s+(\\d+) / (\\d+)").matcher(out);
        assertTrue(m.find(), "profile block expected, got: " + out);
        return Integer.parseInt(m.group(2));
    }

    @Test
    void ext_returnsOnlyFilesWithThatExtension() {
        String out = run("grep", "needle_token", "--ext", ".c", "--source", "srca");
        assertTrue(out.contains("srca/one.c"), out);
        assertTrue(out.contains("srca/Three.C"), "extension compare is case-insensitive like the facet: " + out);
        assertFalse(out.contains("two.py") || out.contains("noext") || out.contains("needle_dot"), out);
    }

    @Test
    void ext_withoutDotIsAcceptedLikeSearch() {
        String withDot = run("grep", "needle_token", "--ext", ".py");
        String noDot = run("grep", "needle_token", "--ext", "py");
        assertTrue(noDot.contains("srca/two.py"), noDot);
        assertEquals(withDot, noDot);
    }

    @Test
    void ext_twoSourcesBothFiltered() {
        String out = run("grep", "needle_token", "--ext", ".c", "--source", "srca,srcb");
        assertTrue(out.contains("srca/one.c") && out.contains("srcb/four.c"), out);
        assertFalse(out.contains("five.txt") || out.contains("two.py"), out);
        String onlyB = run("grep", "needle_token", "--ext", ".c", "--source", "srcb");
        assertTrue(onlyB.contains("srcb/four.c") && !onlyB.contains("srca/"), onlyB);
    }

    @Test
    void ext_withoutMatchingFileGivesNormalNoMatchOutput() {
        String out = run("grep", "needle_token", "--ext", ".zzz");
        assertTrue(out.contains("No matches for: needle_token (0 file(s) scanned)"), out);
    }

    @Test
    void ext_countCountsOnlyFilteredFiles() {
        String out = run("grep", "needle_token", "--ext", ".c", "--count", "true");
        assertTrue(out.contains("3 matching line(s) in 3 file(s)"), out);
    }

    @Test
    void ext_filteredGrepOpensFewerFiles() {
        int all = filesOpened(run("grep", "needle_token", "--profile", "true"));
        int filtered = filesOpened(run("grep", "needle_token", "--ext", ".c", "--profile", "true"));
        assertEquals(3, filtered);
        assertTrue(filtered < all, "filtered " + filtered + " must be below " + all);
    }

    @Test
    void withoutExt_outputUnchangedByBlankExt() {
        String plain = run("grep", "needle_token");
        assertTrue(plain.contains("two.py") && plain.contains("five.txt"), plain);
        assertEquals(plain, run("grep", "needle_token", "--ext", ""));
    }

    @Test
    void profileDefaultsToFalseAndTrueShowsBlock() {
        assertFalse(run("grep", "needle_token").contains("Profile (grep)"));
        assertFalse(run("grep", "needle_token", "--profile", "false").contains("Profile (grep)"));
        assertTrue(run("grep", "needle_token", "--profile", "true").contains("Profile (grep)"));
    }

    @Test
    void fileExtFollowsViewRule() {
        assertEquals(".c", NodeItemIterator.fileExt("p/dir.x/a.C"));
        assertNull(NodeItemIterator.fileExt("p/noext"));
        assertNull(NodeItemIterator.fileExt("p/.hidden"));
        assertNull(NodeItemIterator.fileExt("p/dir.x/noext"));
        assertEquals(".gz", NodeItemIterator.fileExt("p/a.tar.gz"));
    }
}
