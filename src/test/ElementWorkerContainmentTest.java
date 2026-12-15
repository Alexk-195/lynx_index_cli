// @file_purpose Tests for crash containment by the parse worker (ticket 2452): a worker crash (test-only hook) costs one file, is recorded in parsed_files.error and not retried; crash storm guard; fallback; inprocess mode.
// @keywords ElementWorkerContainmentTest ParseWorkerPool ParseWorkerMain LYNX_TEST_CRASH test_hooks crash storm Skipped fallback inprocess element_parse_mode elementSkipped fromConfig
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.Elements;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.parsing.Element;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.ElementLimits;
import lynxindex.parsing.ParseWorkerMain;
import lynxindex.parsing.ParseWorkerPool;
import lynxindex.refresh.DiskScanner;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import lynxindex.status.StatusElementsSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementWorkerContainmentTest {
    @TempDir Path tempDir;
    private Path src;
    private Projects.Entry proj;

    private static final String OK = "package p;\npublic class A {\n  void m() {}\n}\n";
    private static final String BAD = "// " + ParseWorkerMain.HOOK_CRASH + "\npackage p;\npublic class C {\n  void m() {}\n}\n";

    @BeforeEach
    void setUp() throws Exception {
        src = tempDir.resolve("src");
        Files.createDirectory(src);
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Parsers.clearCache();
        Database.setGateCheck(true);
        proj = Database.writeChunk(() -> new Projects(Database.getConnection())
            .ensureWithRootNode("src", src.toString(), new Nodes(Database.getConnection())));
    }

    @AfterEach
    void tearDown() {
        Database.setGateCheck(false);
        if (Database.isInitialized()) Database.close();
        Parsers.clearCache();
    }

    /** One refresh core as SourceRefresher runs it: convert markers, reconcile, prune, backfill. */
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
        Reconciler rec = reconciler(indexer);
        rec.convertCrashMarkers();
        rec.reconcile(disk, indexed);
        rec.prune(disk, indexed);
        rec.backfillElements(disk, indexed);
        return rec;
    }

    private Reconciler reconciler(ElementIndexer indexer) {
        var c = Database.getConnection();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false);
        return new Reconciler(new Nodes(c), new Chunks(c), new NodesFts(c), proj, console,
            new RefreshProgress(console, null), () -> {}, indexer);
    }

    private long nodeId(String path) throws Exception {
        return Database.read(() -> new Nodes(Database.getConnection()).listFilesByProject(proj.id()))
            .stream().filter(n -> n.path().equals(path)).findFirst().orElseThrow().id();
    }

    private Elements.ParsedFile parsed(long id) throws Exception {
        return Database.read(() -> new Elements(Database.getConnection()).findParsed(id));
    }


    private ParseWorkerPool realPool(int maxDeaths) {
        return new ParseWorkerPool(ParseWorkerPool.defaultCommand("256m", tempDir,
            List.of("-D" + ParseWorkerMain.TEST_HOOKS_PROPERTY + "=true")), 30_000, maxDeaths, tempDir);
    }

    private ElementIndexer indexer(ParseWorkerPool pool) {
        return new ElementIndexer(ElementLimits.DEFAULTS, () -> {}, pool);
    }

    private int elementCount(long id) throws Exception {
        return Database.read(() -> new Elements(Database.getConnection()).countForFile(id));
    }

    @Test
    void crashedFileIsContainedRecordedAndNotRetried() throws Exception {
        Files.writeString(src.resolve("A.java"), OK);
        Files.writeString(src.resolve("Bad.java"), BAD);
        Files.writeString(src.resolve("Z.java"), OK.replace("class A", "class Z"));
        ParseWorkerPool pool = realPool(5);
        Reconciler rec;
        try (ElementIndexer ix = indexer(pool)) {
            rec = pass(ix);
        }
        assertEquals(1, pool.deaths());
        assertEquals(2, pool.spawns(), "respawned once after the crash");
        assertEquals(1, rec.elementFailures);
        assertEquals(2, rec.elementFilesParsed);
        Elements.ParsedFile bad = parsed(nodeId("src/Bad.java"));
        assertNotNull(bad.error());
        assertTrue(bad.error().contains("parser process crashed"), bad.error());
        assertEquals(0, elementCount(nodeId("src/Bad.java")));
        for (String ok : List.of("src/A.java", "src/Z.java")) {
            assertNull(parsed(nodeId(ok)).error());
            assertTrue(elementCount(nodeId(ok)) > 0);
        }
        // second refresh: nothing is retried, no worker is even started
        ParseWorkerPool pool2 = realPool(5);
        try (ElementIndexer ix = indexer(pool2)) {
            Reconciler rec2 = pass(ix);
            assertEquals(0, rec2.elementIndexCalls);
        }
        assertEquals(0, pool2.spawns());
        assertEquals(bad.error(), parsed(nodeId("src/Bad.java")).error());
        // a changed file gets a new chance
        Files.writeString(src.resolve("Bad.java"), OK.replace("class A", "class Bad"));
        Files.setLastModifiedTime(src.resolve("Bad.java"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        try (ElementIndexer ix = indexer(realPool(5))) {
            pass(ix);
        }
        assertNull(parsed(nodeId("src/Bad.java")).error());
    }

    @Test
    void crashStormStopsElementIndexingAndSkippedFilesAreRetriedLater() throws Exception {
        for (int i = 0; i < 5; i++) Files.writeString(src.resolve("Bad" + i + ".java"), BAD.replace("class C", "class C" + i));
        Files.writeString(src.resolve("Good.java"), OK);
        ParseWorkerPool pool = realPool(2);
        Reconciler rec;
        try (ElementIndexer ix = indexer(pool)) {
            rec = pass(ix);
        }
        assertTrue(pool.isStopped());
        assertEquals(2, pool.deaths());
        assertEquals(2, rec.elementFailures);
        assertTrue(rec.elementSkipped >= 3, "skipped " + rec.elementSkipped);
        // skipped files have no parsed_files row, so a later refresh (new pool) tries them
        int noRow = 0;
        for (int i = 0; i < 5; i++) if (parsed(nodeId("src/Bad" + i + ".java")) == null) noRow++;
        assertTrue(noRow >= 3);
        // the unrelated good file is either indexed or skipped, never marked with an error
        Elements.ParsedFile good = parsed(nodeId("src/Good.java"));
        assertTrue(good == null || good.error() == null);
    }

    @Test
    void unavailableWorkerFallsBackToInProcessParsing() throws Exception {
        Files.writeString(src.resolve("A.java"), OK);
        ParseWorkerPool pool = new ParseWorkerPool(List.of("/nonexistent/java"), 1000, 5, tempDir);
        Reconciler rec;
        try (ElementIndexer ix = indexer(pool)) {
            rec = pass(ix);
        }
        assertTrue(pool.isUnavailable());
        assertEquals(1, rec.elementFilesParsed);
        assertEquals(0, rec.elementFailures);
        assertTrue(elementCount(nodeId("src/A.java")) > 0);
    }

    @Test
    void inprocessModeUsesNoWorker() throws Exception {
        Files.writeString(src.resolve("A.java"), BAD.replace("// " + ParseWorkerMain.HOOK_CRASH, "// plain"));
        LynxIndexConfiguration cfg = new LynxIndexConfiguration();
        cfg.element_parse_mode = "inprocess";
        Reconciler rec;
        try (ElementIndexer ix = ElementIndexer.fromConfig(cfg, () -> {})) {
            rec = pass(ix);
        }
        assertEquals(1, rec.elementFilesParsed);
        // default mode builds a worker-backed indexer; closing it before any parse starts no process
        try (ElementIndexer ix = ElementIndexer.fromConfig(new LynxIndexConfiguration(), () -> {})) {
            assertNotNull(ix);
        }
    }
}
