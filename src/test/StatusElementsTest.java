// @file_purpose Tests for per-source element stats and failed-file list in the status command (ticket 2403).
// @keywords StatusElementsTest StatusElementsSection parsed_files sectionCountsPerSource failureListIsLimited detailsListsFailedFilesWithMessages ELEMENTS --details
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.Elements;
import lynxindex.LynxIndexCLI;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.parsing.Element;
import lynxindex.status.StatusElementsSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StatusElementsTest {
    @TempDir Path tempDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Parsers.clearCache();
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1";
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
    }

    @AfterEach
    void tearDown() {
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
        Parsers.clearCache();
    }

    private String run(String... args) {
        baos.reset();
        cli.setExitCode(0);
        cli.initializeArgs(args);
        cli.runNonInteractive();
        return baos.toString();
    }

    /** Source with 3 files: A parsed (2 elements), B parsed (1), C failed. Second source "other" untouched. */
    private void seed() throws Exception {
        Database.writeChunk(() -> {
            var c = Database.getConnection();
            Nodes nodes = new Nodes(c);
            Projects projects = new Projects(c);
            Projects.Entry p = projects.ensureWithRootNode("jsrc", "/tmp/jsrc", nodes);
            projects.ensureWithRootNode("other", "/tmp/other", nodes);
            long pid = new Parsers(c).idFor("java@1");
            Elements el = new Elements(c);
            long a = nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_FILE, "jsrc/A.java", 1L, 1L).entry().id();
            long b = nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_FILE, "jsrc/B.java", 1L, 1L).entry().id();
            long f = nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_FILE, "jsrc/C.java", 1L, 1L).entry().id();
            el.insertAll(a, List.of(new Element("cls", "A", null, 1, 5, null, null, null, null),
                new Element("mth", "A.m()", "void", 2, 3, null, null, null, 0)));
            el.upsertParsed(a, pid, null);
            el.insertAll(b, List.of(new Element("cls", "B", null, 1, 2, null, null, null, null)));
            el.upsertParsed(b, pid, null);
            el.upsertParsed(f, pid, "parse error near line 7");
            return null;
        });
    }

    @Test
    void sectionCountsPerSource() throws Exception {
        seed();
        var res = StatusElementsSection.collect(Database.getConnection(), true, null);
        assertNull(res.error());
        var row = res.rows().stream().filter(r -> r.source().equals("jsrc")).findFirst().orElseThrow();
        assertEquals(3, row.parsedFiles());
        assertEquals(1, row.failedFiles());
        assertEquals(3, row.elements());
        var other = res.rows().stream().filter(r -> r.source().equals("other")).findFirst().orElseThrow();
        assertEquals(0, other.parsedFiles());
        assertEquals(1, res.failures().size());
        assertEquals("jsrc/C.java", res.failures().get(0).path());
        assertEquals("parse error near line 7", res.failures().get(0).error());
    }

    @Test
    void failureListIsLimited() throws Exception {
        seed();
        Database.writeChunk(() -> {
            var c = Database.getConnection();
            Nodes nodes = new Nodes(c);
            Projects.Entry p = new Projects(c).listAll().stream().filter(x -> x.name().equals("jsrc")).findFirst().orElseThrow();
            long pid = new Parsers(c).idFor("java@1");
            for (int i = 0; i < 30; i++) {
                long id = nodes.addOrUpdate(p.id(), p.rootNodeId(), Nodes.TYPE_FILE, "jsrc/F" + i + ".java", 1L, 1L).entry().id();
                new Elements(c).upsertParsed(id, pid, "err " + i);
            }
            return null;
        });
        var res = StatusElementsSection.collect(Database.getConnection(), true, null);
        assertEquals(StatusElementsSection.MAX_FAILURES, res.failures().size());
        assertEquals(31, res.rows().stream().filter(r -> r.source().equals("jsrc")).findFirst().orElseThrow().failedFiles());
    }

    @Test
    void defaultStatusShowsCountsButNotFailedFiles() throws Exception {
        seed();
        String out = run("status");
        assertTrue(out.contains("ELEMENTS"), out);
        String line = java.util.Arrays.stream(out.split("\n")).filter(l -> l.contains("jsrc")).findFirst().orElse("");
        assertTrue(line.matches(".*jsrc\\s*\\|\\s*3\\s*\\|\\s*1\\s*\\|\\s*3.*"), "row: " + line + "\n" + out);
        assertFalse(out.contains("parse error near line 7"), out);
    }

    @Test
    void detailsListsFailedFilesWithMessages() throws Exception {
        seed();
        String out = run("status", "--details", "true");
        assertTrue(out.contains("Failed element files"), out);
        assertTrue(out.contains("jsrc/C.java") && out.contains("parse error near line 7"), out);
    }
}
