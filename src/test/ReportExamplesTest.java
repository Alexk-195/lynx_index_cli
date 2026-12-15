// @file_purpose Tests for the built-in example reports and the report guide (ticket 2830): every example passes the guard and runs on a fixture index, install is idempotent and deletable, guide served by help --reports, skill and help point to it
// @keywords ReportExamplesTest report_examples examples guard fixture index help --reports docs/reports.md skill pointer guide
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ReportExamplesTest {

    @TempDir
    Path tempDir;

    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos, true), false));
        try (Statement st = Database.getConnection().createStatement()) {
            st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'src', '/x')");
            st.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path, size_bytes, mtime, skip_reason) VALUES "
                + "(9, 1, NULL, 2, 2, 'src', NULL, 1, NULL), "
                + "(10, 1, 9, 1, 2, 'src/Foo.java', 300, 1000, NULL), "
                + "(11, 1, 9, 1, 2, 'src/Bar.c', 5000, 2000, NULL), "
                + "(12, 1, 9, 1, 5, 'src/blob.bin', 90000, 3000, 'BINARY'), "
                + "(13, 1, 9, 1, 2, 'src/Broken.java', 40, 4000, NULL)");
            st.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            st.execute("INSERT INTO parsed_files (file_id, parser_id, error) VALUES (10, 1, NULL), (13, 1, 'parse timed out')");
            st.execute("INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, return_type, start_line, end_line, doc_text, doc_start_line, doc_end_line) VALUES "
                + "(1, 10, NULL, 'cls', 'a.Foo', NULL, 1, 40, 'A class', 1, 1), "
                + "(2, 10, 1, 'mth', 'a.Foo.run(int)', 'void', 5, 30, NULL, NULL, NULL), "
                + "(3, 10, 1, 'mth', 'a.Foo.stop()', 'int', 32, 34, 'Stops', 31, 31)");
        }
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private String run(String... args) {
        baos.reset();
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString(StandardCharsets.UTF_8);
    }

    @Test
    void everyExamplePassesTheGuard() throws Exception {
        for (ReportExamples.Example e : ReportExamples.ALL) {
            List<ReportSql.Param> declared = ReportSql.parseParams(e.params());
            assertDoesNotThrow(() -> ReportSql.validate(Database.getPath(), e.sql(), declared), e.name());
            ReportSql.checkName(e.name());
            ReportSql.checkDescription(e.description());
        }
        assertEquals(8, ReportExamples.ALL.size());
    }

    @Test
    void installRunDeleteAndReinstall() {
        String out = run("report_examples");
        assertTrue(out.contains("Installed 8 of 8"), out);
        String list = run("report_list");
        for (ReportExamples.Example e : ReportExamples.ALL) assertTrue(list.contains(e.name()), e.name() + ": " + list);
        assertTrue(run("report_examples").contains("already present"));

        String largest = run("report_run", "largest_files", "--params", "source=src");
        assertTrue(largest.indexOf("src/blob.bin") < largest.indexOf("src/Bar.c") && largest.contains("(4 rows"), largest);
        String ext = run("report_run", "files_per_extension", "--params", "source=src");
        assertTrue(ext.contains("java") && ext.contains("bin") && ext.contains("c"), ext);
        String skipped = run("report_run", "skipped_files", "--params", "source=src");
        assertTrue(skipped.contains("src/blob.bin") && skipped.contains("BINARY") && skipped.contains("(1 row"), skipped);
        String errors = run("report_run", "parse_errors", "--params", "source=src");
        assertTrue(errors.contains("src/Broken.java") && errors.contains("parse timed out") && errors.contains("(1 row"), errors);
        String overview = run("report_run", "source_overview", "--params", "source=src");
        assertTrue(overview.contains("src") && overview.contains("(1 row"), overview);
        assertTrue(overview.replaceAll("\\s+", " ").contains("src | 4 | 1 | 95340 | 1 | 1 | 3"), overview);
        String kinds = run("report_run", "element_kinds", "--params", "source=src");
        assertTrue(kinds.contains("java") && kinds.contains("method") && kinds.contains("class"), kinds);
        String undoc = run("report_run", "undocumented_elements", "--params", "source=src,min_lines=10");
        assertTrue(undoc.contains("a.Foo.run(int)") && !undoc.contains("a.Foo.stop()") && !undoc.contains("| a.Foo |"), undoc);
        String longest = run("report_run", "longest_functions", "--params", "source=src");
        assertTrue(longest.indexOf("a.Foo.run(int)") < longest.indexOf("a.Foo.stop()") && longest.contains("(2 rows"), longest);

        // the owner can delete one; reinstall adds only the missing one
        assertTrue(run("report_delete", "parse_errors").contains("deleted"));
        assertTrue(run("report_examples").contains("Installed 1 of 8"));
        assertTrue(run("report_list").contains("parse_errors"));
    }

    @Test
    void existingReportWithSameNameIsNotOverwritten() {
        run("report_add", "largest_files", "--description", "mine", "--sql", "SELECT 1 AS one FROM v_files LIMIT 1");
        assertTrue(run("report_examples").contains("Installed 7 of 8"));
        assertTrue(run("report_list").contains("| mine"));
    }

    @Test
    void examplesNotExposedOverMcp() {
        assertNull(McpToolRegistrar.commandOf("report_examples"));
        assertEquals("report_run", McpToolRegistrar.commandOf("report_run"));
    }

    @Test
    void guideExamplesAreValid() throws Exception {
        for (String sql : new String[]{
            "SELECT m.name, m.start_line FROM v_elements m JOIN v_elements c ON c.id = m.parent_id WHERE m.source = :source AND c.kind = 'cls' AND c.name = :class AND m.kind = 'mth' ORDER BY m.start_line",
            "SELECT top_dir, count(*) AS files, sum(size_bytes) AS bytes FROM v_files WHERE source = :source AND type = 'file' GROUP BY top_dir ORDER BY bytes DESC LIMIT 50",
            "SELECT path, datetime(mtime, 'unixepoch') AS changed FROM v_files WHERE source = :source AND type = 'file' ORDER BY mtime DESC LIMIT 30",
            "WITH t AS (SELECT return_type FROM v_elements WHERE source = :source AND kind = 'mth' AND return_type IS NOT NULL) SELECT return_type, count(*) AS n FROM t GROUP BY return_type ORDER BY n DESC LIMIT 20",
            "SELECT path FROM v_files WHERE source = :source AND path >= :dir AND path < :dir || '0'",
            "SELECT path FROM v_files WHERE source = :source AND path LIKE :prefix || '%'"}) {
            String ps = sql.contains(":class") ? "source,class" : sql.contains(":dir") ? "source,dir" : sql.contains(":prefix") ? "source,prefix" : "source";
            List<ReportSql.Param> declared = ReportSql.parseParams(ps);
            assertDoesNotThrow(() -> ReportSql.validate(Database.getPath(), sql, declared), sql);
        }
        String guide = Files.readString(Path.of("docs/reports.md"));
        for (String must : new String[]{"WITH RECURSIVE", "v_files", "v_elements", ":name", "5 seconds", "report_add_examples"}) {
            assertTrue(guide.contains(must), must);
        }
        for (String v : new String[]{"chunk_count", "parse_error", "top_dir", "line_count", "has_doc", "language", "parent_name", "skip_reason"}) {
            assertTrue(guide.contains("`" + v + "`"), v);
        }
    }

    @Test
    void helpReportsServesTheGuideAndSkillPointsToIt() throws Exception {
        byte[] expected = Files.readAllBytes(Path.of("docs/reports.md"));
        baos.reset();
        cli.initializeArgs(new String[]{"help --reports true"});
        cli.runNonInteractive();
        assertArrayEquals(expected, baos.toByteArray(), baos.toString(StandardCharsets.UTF_8));

        String skill = Files.readString(Path.of("skills/lynx-search/SKILL.md"));
        // Ticket 2870: the guide is the supporting file references/reports.md over MCP, help(reports=true) otherwise
        assertTrue(skill.contains("`references/reports.md`") && skill.contains("help(reports=true)"));
        // usage only: no view column documentation in the skill
        assertFalse(skill.contains("chunk_count") || skill.contains("parse_error") || skill.contains("has_doc"));
        String help = run("help --skill false");
        assertTrue(help.contains("help(reports=true)") && help.contains("report_run"), help);
    }
}
