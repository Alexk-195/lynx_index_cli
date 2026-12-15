// @file_purpose Tests for the added commands: grep, read_file_lines, recent, remove_source, status
// @keywords grep read_file_lines recent remove_source status --ignore_case --fixed
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the SQLite-side behavior of the read/admin commands added for CLI + agent parity.
 * Meilisearch-dependent paths (facet counts, doc deletion, reindex) are covered by the existing
 * Meili integration suites and are not reachable here; these tests assert the offline behavior,
 * which is where all the new logic lives.
 */
@org.junit.jupiter.api.Tag("slow")
public class NewCommandsTest {

    @TempDir
    Path tempDir;

    /** Source files live here, separate from the DB files in tempDir so they aren't walked. */
    private Path srcDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private Connection conn;
    private Nodes nodes;
    private Chunks chunks;

    @BeforeEach
    void setUp() throws Exception {
        srcDir = tempDir.resolve("src");
        Files.createDirectory(srcDir);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        conn = Database.getConnection();
        nodes = new Nodes(conn);
        chunks = new Chunks(conn);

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

    private Path writeFile(String name, String content) throws Exception {
        Path f = srcDir.resolve(name);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
        return f;
    }

    private static String pad(String prefix, int approxBytes) {
        StringBuilder sb = new StringBuilder(prefix).append("\n");
        String line = "// filler line to push the file over the chunk threshold\n";
        while (sb.length() < approxBytes) sb.append(line);
        return sb.toString();
    }

    /** Index a small corpus under source "proj" and return nothing. */
    private void indexProj() throws Exception {
        writeFile("main.c", pad("int kmalloc_node(int x) { return x; }", 2048));
        writeFile("util/helper.c", pad("void HELPER_FUNC(void) {}", 2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
    }

    // -------------------------------------------------------------------------
    // grep
    // -------------------------------------------------------------------------

    @Test
    void grep_regexMatch_returnsPathLineText() throws Exception {
        indexProj();
        String out = run("grep", "kmalloc_\\w+");
        assertTrue(out.contains("proj/main.c"), "Must report the matching file. Got: " + out);
        assertTrue(out.contains("match"), "Must report a match summary. Got: " + out);
    }

    @Test
    void grep_ignoreCase_matchesRegardlessOfCase() throws Exception {
        indexProj();
        String out = run("grep", "helper_func", "--ignore_case", "true");
        assertTrue(out.contains("proj/util/helper.c"),
            "Case-insensitive grep must match HELPER_FUNC. Got: " + out);
    }

    @Test
    void grep_fixed_treatsPatternAsLiteral() throws Exception {
        writeFile("re.c", pad("value = a[0] + b[1]; // a[0] literal", 2048));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        // "a[0]" is a valid regex (char class) but --fixed forces literal substring match
        String out = run("grep", "a[0]", "--fixed", "true");
        assertTrue(out.contains("proj/re.c"), "Fixed-string grep must find literal a[0]. Got: " + out);
    }

    @Test
    void grep_invalidRegex_reportsError() throws Exception {
        indexProj();
        String out = run("grep", "[unclosed");
        assertTrue(out.contains("Invalid regex"), "Bad regex must be reported. Got: " + out);
    }

    @Test
    void grep_noMatch_reportsNone() throws Exception {
        indexProj();
        String out = run("grep", "zzz_no_such_token_zzz");
        assertTrue(out.contains("No matches"), "Empty result must be reported. Got: " + out);
    }

    @Test
    void grep_limit_truncatesAndReports() throws Exception {
        // Many matching lines in one file
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) sb.append("MARKER line ").append(i).append("\n");
        writeFile("many.c", sb.toString());
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        String out = run("grep", "MARKER", "--limit", "5");
        assertTrue(out.contains("stopped at --limit"),
            "Hitting --limit must be reported. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // read_file_lines (whole file)
    // -------------------------------------------------------------------------

    @Test
    void getFile_returnsWholeFile() throws Exception {
        indexProj();
        String out = run("read_file_lines", "proj/main.c");
        assertTrue(out.contains("kmalloc_node"), "Must return file content. Got head: "
            + out.substring(0, Math.min(120, out.length())));
        assertTrue(out.contains("path: proj/main.c"), "Must print the resolved path. Got: " + out);
    }

    @Test
    void getFile_unknownPath_reportsError() throws Exception {
        indexProj();
        String out = run("read_file_lines", "proj/does_not_exist.c");
        assertTrue(out.contains("Unknown path: proj/does_not_exist.c"),
            "Unknown path must be reported. Got: " + out);
    }

    @Test
    void getFile_maxLines_truncates() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 50; i++) sb.append("line ").append(i).append("\n");
        writeFile("big.c", sb.toString());
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");
        String out = run("read_file_lines", "proj/big.c", "--max_lines", "10");
        assertTrue(out.contains("Truncated"), "Truncation must be reported. Got: " + out);
    }

    @Test
    void removedReaders_cli_answerNoticeNamingReadFileLines() throws Exception {
        indexProj();
        for (String old : new String[]{"read_chunk", "read_file", "read_lines"}) {
            String out = run(old, "proj/main.c");
            assertTrue(out.contains("Unknown command: " + old + ". Replaced by read_file_lines in 9.11.0: read_file_lines(uid=C-...) for a search hit,"
                + " read_file_lines(path, start_line, end_line) for a range."), old + " -> " + out);
            assertFalse(out.contains("kmalloc_node"), "nothing is dispatched: " + out);
        }
    }

    @Test
    void getFile_negativeMaxLines_isAnError() throws Exception {
        indexProj();
        String out = run("read_file_lines", "proj/main.c", "--max_lines", "-1");
        assertTrue(out.contains("max_lines must be 0 (no limit) or more"), "Got: " + out);
    }

    // -------------------------------------------------------------------------
    // recent
    // -------------------------------------------------------------------------

    @Test
    void recent_listsNewestFirst() throws Exception {
        Path older = writeFile("older.c", pad("a", 2048));
        Path newer = writeFile("newer.c", pad("b", 2048));
        Files.setLastModifiedTime(older, FileTime.fromMillis(1_000_000_000_000L));
        Files.setLastModifiedTime(newer, FileTime.fromMillis(2_000_000_000_000L));
        run("refresh", "--dir", srcDir.toString(), "--source", "proj");

        String out = run("recent");
        int posNewer = out.indexOf("newer.c");
        int posOlder = out.indexOf("older.c");
        assertTrue(posNewer >= 0 && posOlder >= 0, "Both files must be listed. Got: " + out);
        assertTrue(posNewer < posOlder, "Newer file must appear before older. Got: " + out);
    }

    @Test
    void recent_emptyIndex_reportsNone() {
        String out = run("recent");
        assertTrue(out.contains("No indexed files"), "Empty index must be reported. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // remove_source
    // -------------------------------------------------------------------------

    @Test
    void removeSource_deletesAllRows() throws Exception {
        indexProj();
        assertFalse(nodes.listFilesByProject(projId("proj")).isEmpty(), "Precondition: proj has files");

        String out = run("remove_source", "proj");
        assertTrue(out.contains("Removed source 'proj'"), "Must confirm removal. Got: " + out);

        assertNull(new Projects(conn).findByName("proj"), "Project row must be gone");
        assertEquals(0, chunks.count(), "All chunks must be deleted");
        assertNull(nodes.findByPath("proj/main.c"), "File node must be deleted");
    }

    @Test
    void removeSource_withElementsAndParsedFiles_noFkError() throws Exception {
        indexProj();
        long fileId = nodes.findByPath("proj/main.c").id();
        try (java.sql.Statement s = conn.createStatement()) {
            // indexProj() already parsed main.c (C has an extractor since #2490): start from empty rows
            s.execute("DELETE FROM elements");
            s.execute("DELETE FROM parsed_files");
            s.execute("INSERT OR IGNORE INTO parsers (name) VALUES ('c@1')");
            s.execute("INSERT INTO parsed_files (file_id, parser_id) VALUES (" + fileId
                + ", (SELECT id FROM parsers WHERE name = 'c@1'))");
            s.execute("INSERT INTO elements (id, file_id, kind, qualified_name, start_line, end_line)"
                + " VALUES (1, " + fileId + ", 'cls', 'A', 1, 9)");
            s.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, start_line, end_line)"
                + " VALUES (2, " + fileId + ", 1, 'mth', 'A.m()', 2, 3)");
        }
        String out = run("remove_source", "proj");
        assertTrue(out.contains("Removed source 'proj'"), "Must confirm removal. Got: " + out);
        try (java.sql.Statement s = conn.createStatement()) {
            for (String t : new String[] {"elements", "parsed_files"}) {
                try (java.sql.ResultSet rs = s.executeQuery("SELECT count(*) FROM " + t)) {
                    assertEquals(0, rs.getInt(1), t + " must be cascaded away");
                }
            }
        }
    }

    @Test
    void removeSource_reportsPhaseTimings() throws Exception {
        indexProj();
        String out = run("remove_source", "proj");
        // A run that takes minutes must say what it is doing while it does it.
        assertTrue(out.contains("done in"), "Must report per-phase timings. Got: " + out);
    }

    @Test
    void removeSource_unknown_reportsError() {
        String out = run("remove_source", "nope");
        assertTrue(out.contains("not found"), "Unknown source must be reported. Got: " + out);
    }

    @Test
    void removeSource_leavesOtherSourcesIntact() throws Exception {
        indexProj();
        // A second source in the same DB
        Path other = tempDir.resolve("other");
        Files.createDirectory(other);
        Files.writeString(other.resolve("x.c"), pad("int x;", 2048));
        run("refresh", "--dir", other.toString(), "--source", "keep");

        run("remove_source", "proj");
        assertNull(new Projects(conn).findByName("proj"), "Removed source gone");
        assertNotNull(new Projects(conn).findByName("keep"), "Other source must remain");
        assertNotNull(nodes.findByPath("keep/x.c"), "Other source's nodes must remain");
    }

    // -------------------------------------------------------------------------
    // status
    // -------------------------------------------------------------------------

    @Test
    void status_reportsDatabaseFacts() throws Exception {
        indexProj();
        String out = run("status");
        assertTrue(out.contains("Database :"), "Must show DB path. Got: " + out);
        assertTrue(out.contains("Schema   : v" + DatabaseSchema.SCHEMA_VERSION),
            "Must show current schema version. Got: " + out);
        assertTrue(out.contains("Sources  : 1"), "Must count sources. Got: " + out);
    }

    @Test
    void status_reportsChecks() throws Exception {
        indexProj();
        String out = run("status");
        assertTrue(out.contains("DB schema"), "Must include schema check. Got: " + out);
        assertTrue(out.contains("SQLite FTS5"), "Must include FTS5 check. Got: " + out);
        assertTrue(out.contains("Indexed sources"), "Must include sources check. Got: " + out);
    }

    // -------------------------------------------------------------------------
    // helpers
    // -------------------------------------------------------------------------

    private long projId(String name) throws Exception {
        Projects.Entry e = new Projects(conn).findByName(name);
        assertNotNull(e, "Project must exist: " + name);
        return e.id();
    }
}
