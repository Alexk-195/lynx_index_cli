// @file_purpose Integration tests for find_files command: exact name, substring match, ranking order, source filter
// @keywords find_files trigram FTS5 substring file-search nodes_fts filename match
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;

import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.Tag("slow")
public class FindFilesCommandTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();

        baos = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(baos);
        ConsoleOutput console = new ConsoleOutput(ps, false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    private Path indexFile(String filename, String source) throws Exception {
        Path f = tempDir.resolve(filename);
        Files.writeString(f, "x".repeat(2048));
        run("index_file", f.toString(), "--source", source);
        return f;
    }

    // -------------------------------------------------------------------------
    // Exact name match
    // -------------------------------------------------------------------------

    @Test
    void findFile_exactName_returnsMatch() throws Exception {
        indexFile("main.c", "myproj");
        String out = run("find_files", "main.c");
        assertTrue(out.contains("main.c"), "Expected 'main.c' in output, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Substring / partial match (trigram)
    // -------------------------------------------------------------------------

    @Test
    void findFile_partialName_returnsMatch() throws Exception {
        indexFile("sun_uflash.c", "myproj");
        String out = run("find_files", "uflash");
        assertTrue(out.contains("sun_uflash.c"), "Expected 'sun_uflash.c' for substring 'uflash', got: " + out);
    }

    @Test
    void findFile_partialName_matchesMultiple() throws Exception {
        indexFile("handler_init.c", "proj");
        indexFile("handler_main.c", "proj");
        indexFile("other_file.c", "proj");
        String out = run("find_files", "handler");
        assertTrue(out.contains("handler_init.c"), "Expected handler_init.c, got: " + out);
        assertTrue(out.contains("handler_main.c"), "Expected handler_main.c, got: " + out);
        assertFalse(out.contains("other_file.c"), "Did not expect other_file.c, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Source filter
    // -------------------------------------------------------------------------

    @Test
    void findFile_sourceFilter_limitsToProject() throws Exception {
        indexFile("utils.c", "proj_a");
        indexFile("utils.c", "proj_b");
        String out = run("find_files", "utils", "--source", "proj_a");
        assertTrue(out.contains("proj_a/utils.c"), "Expected proj_a result, got: " + out);
        assertFalse(out.contains("proj_b/utils.c"), "Did not expect proj_b result, got: " + out);
    }

    @Test
    void findFile_noSourceFilter_returnsAllProjects() throws Exception {
        indexFile("utils.c", "proj_a");
        indexFile("utils.c", "proj_b");
        String out = run("find_files", "utils");
        assertTrue(out.contains("proj_a/utils.c"), "Expected proj_a result, got: " + out);
        assertTrue(out.contains("proj_b/utils.c"), "Expected proj_b result, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Empty result messaging
    // -------------------------------------------------------------------------

    @Test
    void findFile_noMatch_printsEmptyMessage() throws Exception {
        indexFile("hello.c", "proj");
        String out = run("find_files", "zzznomatch");
        assertTrue(out.contains("No files") || out.contains("no files") || out.contains("zzznomatch"),
            "Expected empty-result message, got: " + out);
    }

    // -------------------------------------------------------------------------
    // Ranking order (re-index does not produce duplicates)
    // -------------------------------------------------------------------------

    @Test
    void findFile_reindex_noDuplicateResults() throws Exception {
        Path f = tempDir.resolve("alpha.c");
        Files.writeString(f, "x".repeat(2048));
        run("index_file", f.toString(), "--source", "proj");
        // Re-index same file
        run("index_file", f.toString(), "--source", "proj");

        String out = run("find_files", "alpha");
        // Count occurrences of "alpha.c" in the output
        int count = 0;
        int idx = 0;
        while ((idx = out.indexOf("alpha.c", idx)) != -1) {
            count++;
            idx++;
        }
        assertTrue(count <= 2, "Expected at most one result row for alpha.c, got count=" + count + " in: " + out);
    }

    // -------------------------------------------------------------------------
    // Plain output mode compatibility
    // -------------------------------------------------------------------------

    @Test
    void findFile_plainMode_noAnsiCodes() throws Exception {
        indexFile("widget.c", "proj");
        run("set_mode", "plain");
        String out = run("find_files", "widget");
        assertFalse(out.contains("["), "Expected no ANSI codes in plain mode, got: " + out);
        assertTrue(out.contains("widget.c"), "Expected result in plain mode, got: " + out);
    }

    // -------------------------------------------------------------------------
    // --count (ticket 1950)
    // -------------------------------------------------------------------------

    @Test
    void count_multipleSources_tableSortedWithTotal() throws Exception {
        indexFile("utils.c", "cnt_a");
        indexFile("utils.c", "cnt_b");
        // second file in cnt_b via a distinct name
        Path f = tempDir.resolve("utils_two.c");
        Files.writeString(f, "x".repeat(2048));
        run("index_file", f.toString(), "--source", "cnt_b");
        String out = run("find_files", "utils", "--count", "true");
        assertTrue(out.contains("SOURCE") && out.contains("MATCHES"), out);
        assertTrue(out.contains("3 match(es) in 2 source(s)"), out);
        assertTrue(out.indexOf("cnt_b") < out.indexOf("cnt_a"), "count desc order: " + out);
        assertFalse(out.contains("utils.c"), "no paths expected: " + out);
    }

    @Test
    void count_singleSource_andSourceFilter() throws Exception {
        indexFile("utils.c", "cnt_a");
        indexFile("utils.c", "cnt_b");
        String out = run("find_files", "utils", "--source", "cnt_a", "--count", "true");
        assertTrue(out.contains("cnt_a"), out);
        assertFalse(out.contains("cnt_b"), out);
        assertTrue(out.contains("1 match(es) in 1 source(s)"), out);
    }

    @Test
    void count_zeroMatches_printsInfo() throws Exception {
        indexFile("hello.c", "cnt_a");
        String out = run("find_files", "zzznomatch", "--count", "true");
        assertTrue(out.contains("No files matching: zzznomatch"), out);
        assertFalse(out.contains("MATCHES"), out);
    }

    @Test
    void count_unknownSource_isError() throws Exception {
        indexFile("hello.c", "cnt_a");
        String out = run("find_files", "hello", "--source", "nope", "--count", "true");
        assertTrue(out.contains("Unknown source: nope"), out);
    }

    @Test
    void count_ignoresLimit_andMatchesUnlimitedGlobAndSubstring() throws Exception {
        for (int i = 0; i < 5; i++) indexFile("glob_" + i + ".c", "cnt_a");
        indexFile("glob_x.h", "cnt_b");
        NodesFts nf = new NodesFts(Database.getConnection());
        for (String pat : new String[] {"glob_", "glob_*.c", "glob_?.?", "*.h"}) {
            long expected = nf.search(pat, null, 1000).size();
            long counted = nf.countBySource(pat, null).values().stream().mapToLong(Long::longValue).sum();
            assertEquals(expected, counted, "pattern " + pat);
        }
        String out = run("find_files", "glob_", "--limit", "1", "--count", "true");
        assertTrue(out.contains("6 match(es) in 2 source(s)"), out);
    }

    // -------------------------------------------------------------------------
    // Ticket 2760: --detailed prints stored size and CRC32 hash
    // -------------------------------------------------------------------------

    @Test
    void detailed_showsStoredSizeAndCrc32Hex_defaultOutputUnchanged() throws Exception {
        Path f = indexFile("detail_me.c", "det_a");
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(Files.readAllBytes(f));
        String hex = String.format("%08x", crc.getValue());

        run("set_mode", "plain");
        String plain = run("find_files", "detail_me");
        assertTrue(plain.contains("FILENAME|PATH\n"), plain);
        assertTrue(plain.contains("detail_me.c|det_a/detail_me.c\n"), plain);
        assertFalse(plain.contains("SIZE") || plain.contains("HASH") || plain.contains("size="), plain);

        // ticket 2840: size and hash are table columns, not appended text
        String detailed = run("find_files", "detail_me", "--detailed", "true");
        assertTrue(detailed.contains("FILENAME|PATH|SIZE|HASH\n"), detailed);
        assertTrue(detailed.contains("detail_me.c|det_a/detail_me.c|2048B|" + hex + "\n"), detailed);
        assertFalse(detailed.contains("size=") || detailed.contains("hash="), detailed);
    }

    @Test
    void detailed_decoratedTable_hasSizeAndHashColumns() throws Exception {
        indexFile("detail_box.c", "det_a");
        String out = run("find_files", "detail_box", "--detailed", "true");
        String header = out.lines().filter(l -> l.contains("FILENAME")).findFirst().orElse("");
        assertTrue(header.matches(".*FILENAME.*\\|.*PATH.*\\|.*SIZE.*\\|.*HASH.*"), out);
        assertTrue(out.contains("2048B"), out);
    }

    // -------------------------------------------------------------------------
    // Ticket 2840 review fixes
    // -------------------------------------------------------------------------

    @Test
    void shortName_belowTrigramLength_stillMatchesSubstring() throws Exception {
        indexFile("se.h", "short_a");
        indexFile("other.txt", "short_a");
        String out = run("find_files", "se");
        assertTrue(out.contains("short_a/se.h"), out);
        String one = run("find_files", ".h");
        assertTrue(one.contains("short_a/se.h") && !one.contains("other.txt"), one);
        String cnt = run("find_files", "se", "--count", "true");
        assertTrue(cnt.contains("1 match(es) in 1 source(s)"), cnt);
        // LIKE wildcards in a short name are literal
        assertTrue(run("find_files", "%").contains("No files matching"), "percent is literal");
    }

    @Test
    void limit_outOfRange_isError() throws Exception {
        indexFile("lim.c", "lim_a");
        assertTrue(run("find_files", "lim", "--limit", "0").contains("limit must be between 1 and 1000"));
        assertTrue(run("find_files", "lim", "--limit", "-1").contains("limit must be between 1 and 1000"));
        assertTrue(run("find_files", "lim", "--limit", "1001").contains("limit must be between 1 and 1000"));
        // count ignores limit, also an invalid one
        assertTrue(run("find_files", "lim", "--limit", "0", "--count", "true").contains("1 match(es)"));
    }

    @Test
    void limitHit_footerSaysMoreMatch() throws Exception {
        for (int i = 0; i < 3; i++) indexFile("trunc_" + i + ".c", "lim_a");
        String cut = run("find_files", "trunc_", "--limit", "2");
        assertTrue(cut.contains("2 result(s); limit 2 hit, more files match"), cut);
        String exact = run("find_files", "trunc_", "--limit", "3");
        assertTrue(exact.contains("3 result(s)") && !exact.contains("limit 3 hit"), exact);
    }

    @Test
    void name_blankIsError_trimmed_backslashIsSlash() throws Exception {
        indexFile("bs_file.c", "bs_a");
        String blank = run("find_files", "   ");
        // the argument parser already rejects a blank name; the command guard is a second line
        assertTrue(blank.contains("is required") || blank.contains("name must not be empty"), blank);
        assertTrue(run("find_files", "  bs_file.c  ").contains("bs_a/bs_file.c"));
        assertTrue(run("find_files", "bs_a\\bs_file.c").contains("bs_a/bs_file.c"));
        assertTrue(run("find_files", "bs_a\\*.c").contains("bs_a/bs_file.c"));
    }

    @Test
    void detailed_withCount_isIgnored() throws Exception {
        indexFile("detail_cnt.c", "det_a");
        String out = run("find_files", "detail_cnt", "--count", "true", "--detailed", "true");
        assertTrue(out.contains("1 match(es) in 1 source(s)"), out);
        assertFalse(out.contains("HASH"), out);
    }
}
