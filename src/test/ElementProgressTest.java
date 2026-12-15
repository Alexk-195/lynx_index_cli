// @file_purpose Tests for element counts in refresh progress/summary (ticket 2403): Reconciler counters, backfill progress line, RefreshResult fields.
// @keywords ElementProgressTest elementFilesParsed elementsWritten elementFiles elementFailures backfillElements RefreshProgress RefreshResult element_files
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.parsing.ElementIndexer;
import lynxindex.refresh.DiskScanner;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import lynxindex.refresh.RefreshResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementProgressTest {
    @TempDir Path tempDir;
    private Path src;
    private Projects.Entry proj;
    private ByteArrayOutputStream out;
    private final List<String> phases = new ArrayList<>();

    private static final String V1 = "package p;\npublic class A {\n  void m() {}\n}\n";

    @BeforeEach
    void setUp() throws Exception {
        src = tempDir.resolve("src");
        Files.createDirectory(src);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Parsers.clearCache();
        proj = Database.writeChunk(() -> new Projects(Database.getConnection())
            .ensureWithRootNode("src", src.toString(), new Nodes(Database.getConnection())));
        out = new ByteArrayOutputStream();
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
        Parsers.clearCache();
    }

    private Reconciler pass(ElementIndexer indexer) throws Exception {
        Map<String, DiskScanner.DiskFile> disk = new HashMap<>();
        try (var s = Files.list(src)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                disk.put("src/" + p.getFileName(), new DiskScanner.DiskFile(p,
                    Files.size(p), Files.getLastModifiedTime(p).toMillis()));
            }
        }
        Map<String, Nodes.Entry> indexed = new HashMap<>();
        for (Nodes.Entry n : Database.read(() -> new Nodes(Database.getConnection()).listFilesByProject(proj.id()))) {
            indexed.put(n.path(), n);
        }
        var c = Database.getConnection();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(out), false);
        Reconciler rec = new Reconciler(new Nodes(c), new Chunks(c), new NodesFts(c), proj, console,
            new RefreshProgress(console, (phase, done, total, unit) -> phases.add(phase)), () -> {}, indexer);
        rec.reconcile(disk, indexed);
        rec.prune(disk, indexed);
        rec.backfillElements(disk, indexed);
        return rec;
    }

    @Test
    void hookCountsFilesAndElements() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        Files.writeString(src.resolve("B.java"), "class B {");
        Reconciler rec = pass(new ElementIndexer(bytes -> {
            if (new String(bytes).contains("class B")) throw new IllegalStateException("boom");
            return lynxindex.parsing.JavaElementExtractor.extract(bytes);
        }, () -> {}));
        assertEquals(2, rec.elementIndexCalls);
        assertEquals(1, rec.elementFilesParsed);
        assertEquals(1, rec.elementFailures);
        assertTrue(rec.elementsWritten >= 2, "class A and method m, got " + rec.elementsWritten);
    }

    @Test
    void backfillCountsAndShowsOwnProgressLine() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(null); // chunks only
        out.reset();
        phases.clear();
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.elementFilesParsed);
        assertTrue(rec.elementsWritten >= 2);
        String text = out.toString();
        assertTrue(text.contains("Elements backfill"), text);
        assertTrue(text.contains("files=1") && text.contains("failed=0"), text);
        assertTrue(phases.contains("elements backfill"), phases.toString());
    }

    @Test
    void noElementLineWhenNothingParsed() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(new ElementIndexer());
        out.reset();
        pass(new ElementIndexer());
        assertFalse(out.toString().contains("Elements backfill"), out.toString());
    }

    @Test
    void refreshResultCarriesElementCounts() {
        RefreshResult r = new RefreshResult("s", true, null, 3, 3, 0, 0, 0, 0, false, 2, 5, 40);
        assertEquals(5, r.elementFiles());
        assertEquals(40, r.elementsWritten());
        assertEquals(0, new RefreshResult("s", true, null, 1, 1, 0, 0, 0, 0, false, 2).elementsWritten());
        assertEquals(0, RefreshResult.failure("s", "e").elementFiles());
    }

    @Test
    void refreshSummaryLineShowsElementCounts() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        lynxindex.LynxIndexCLI cli = new lynxindex.LynxIndexCLI();
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1";
        cli.setConsole(new ConsoleOutput(new PrintStream(buf), false));
        try {
            cli.initializeArgs(new String[] {"refresh", "--dir", src.toString(), "--source", "sumsrc"});
            cli.runNonInteractive();
        } finally {
            cli.close();
        }
        String text = buf.toString();
        assertTrue(text.contains("element_files=1"), text);
        assertTrue(text.contains("elements="), text);
        assertFalse(text.contains("element_failures="), text);
    }
}
