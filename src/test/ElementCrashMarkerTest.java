// @file_purpose Tests for the element parse crash marker (ticket 2451): marker before parse, overwritten by result, converted at refresh start, never retried, in-flight marker of another thread kept.
// @keywords ElementCrashMarkerTest IN_PROGRESS CRASHED convertCrashMarkers SimulatedDeath backfillElements elementIndexCalls StatusElementsSection ElementIndexer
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
import lynxindex.parsing.JavaElementExtractor;
import lynxindex.parsing.ParserRegistry;
import lynxindex.refresh.DiskScanner;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import lynxindex.status.StatusElementsSection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementCrashMarkerTest {
    @TempDir Path tempDir;
    private Path src;
    private Projects.Entry proj;

    private static final String V1 = "package p;\npublic class A {\n  void m() {}\n}\n";
    private static final ParserRegistry.Entry JAVA2 =
        new ParserRegistry.Entry("java", "tree_sitter_java", "java@2", List.of(".java"));

    /** Stands in for a native crash: not caught by the indexer, so the marker stays and no result is written. */
    static final class SimulatedDeath extends Error {}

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

    /** Runs pass() with an extractor that dies; the Error escapes the indexer like a dead process would. */
    private void crashingPass() {
        assertThrows(SimulatedDeath.class, () -> pass(new ElementIndexer(b -> { throw new SimulatedDeath(); })));
    }

    @Test
    void markerIsWrittenBeforeParseAndReplacedBySuccess() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        AtomicReference<String> seen = new AtomicReference<>();
        pass(null); // creates the node only
        long id = nodeId("src/A.java");
        ElementIndexer ix = new ElementIndexer(b -> {
            try { seen.set(parsed(id).error()); } catch (Exception e) { throw new IllegalStateException(e); }
            return JavaElementExtractor.extract(b);
        });
        pass(ix);
        assertEquals(ElementIndexer.IN_PROGRESS, seen.get());
        assertNull(parsed(id).error());
    }

    @Test
    void markerIsReplacedByFailure() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(new ElementIndexer(b -> { throw new IllegalStateException("boom"); }));
        String err = parsed(nodeId("src/A.java")).error();
        assertNotNull(err);
        assertTrue(err.contains("boom"), err);
    }

    @Test
    void leftoverMarkerBecomesCrashErrorAndIsNeverRetried() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        crashingPass();
        long id = nodeId("src/A.java");
        assertEquals(ElementIndexer.IN_PROGRESS, parsed(id).error()); // marker left, no result

        AtomicInteger calls = new AtomicInteger();
        ElementIndexer counting = new ElementIndexer(b -> { calls.incrementAndGet(); return JavaElementExtractor.extract(b); });
        Reconciler second = pass(counting);
        assertEquals(0, calls.get());
        assertEquals(0, second.elementIndexCalls);
        assertEquals(0, second.elementBackfillReads);
        assertEquals(ElementIndexer.CRASHED, parsed(id).error());

        Reconciler third = pass(counting);
        assertEquals(0, calls.get());
        assertEquals(0, third.elementIndexCalls);
        assertEquals(ElementIndexer.CRASHED, parsed(id).error());

        var res = Database.read(() -> StatusElementsSection.collect(Database.getConnection(), true, null));
        assertEquals(1, res.failures().size());
        assertEquals("src/A.java", res.failures().get(0).path());
        assertTrue(res.failures().get(0).error().contains("crashed or was killed"), res.failures().get(0).error());
    }

    @Test
    void changedFileIsReparsedAfterCrash() throws Exception {
        Path f = src.resolve("A.java");
        Files.writeString(f, V1);
        crashingPass();
        pass(new ElementIndexer()); // converts, file unchanged: skipped
        long id = nodeId("src/A.java");
        assertEquals(ElementIndexer.CRASHED, parsed(id).error());
        Files.writeString(f, V1 + "// changed\n");
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.updated);
        assertEquals(1, rec.elementIndexCalls);
        assertNull(parsed(id).error());
    }

    @Test
    void changedFileWithLeftoverMarkerIsReparsedInSameRefresh() throws Exception {
        Path f = src.resolve("A.java");
        Files.writeString(f, V1);
        crashingPass();
        Files.writeString(f, V1 + "// changed\n");
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.elementIndexCalls);
        assertNull(parsed(nodeId("src/A.java")).error());
    }

    @Test
    void parserVersionBumpReparsesConvertedRow() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        crashingPass();
        pass(new ElementIndexer()); // converted
        long id = nodeId("src/A.java");
        assertEquals(ElementIndexer.CRASHED, parsed(id).error());
        ElementIndexer v2 = new ElementIndexer(JavaElementExtractor::extract, () -> {},
            (path, h) -> path.endsWith(".java") ? JAVA2 : null);
        Reconciler rec = pass(v2);
        assertEquals(1, rec.elementIndexCalls);
        assertNull(parsed(id).error());
    }

    @Test
    void markerInProgressInAnotherThreadIsNotConverted() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(null);
        long id = nodeId("src/A.java");
        CountDownLatch inParse = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ElementIndexer slow = new ElementIndexer(b -> {
            inParse.countDown();
            try { assertTrue(release.await(30, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            return JavaElementExtractor.extract(b);
        });
        byte[] raw = Files.readAllBytes(src.resolve("A.java"));
        AtomicReference<Throwable> err = new AtomicReference<>();
        Thread t = new Thread(() -> {
            try { slow.indexFile(id, "src/A.java", raw); } catch (Throwable e) { err.set(e); }
        });
        t.start();
        assertTrue(inParse.await(30, TimeUnit.SECONDS));
        int converted = reconciler(new ElementIndexer()).convertCrashMarkers();
        assertEquals(0, converted);
        assertEquals(ElementIndexer.IN_PROGRESS, parsed(id).error());
        release.countDown();
        t.join(30_000);
        assertNull(err.get());
        assertNull(parsed(id).error());
        assertEquals(0, reconciler(new ElementIndexer()).convertCrashMarkers());
    }

    @Test
    void convertDropsStaleElementsAndOnlyTouchesMarkers() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        Files.writeString(src.resolve("B.java"), V1);
        pass(new ElementIndexer());
        long a = nodeId("src/A.java");
        long b = nodeId("src/B.java");
        assertTrue(Database.read(() -> new Elements(Database.getConnection()).countForFile(a)) > 0);
        Database.writeChunk(() -> {
            var c = Database.getConnection();
            long pid = new Elements(c).findParsed(a).parserId();
            new Elements(c).upsertParsed(a, pid, ElementIndexer.IN_PROGRESS);
        });
        assertEquals(1, reconciler(new ElementIndexer()).convertCrashMarkers());
        assertEquals(0, Database.read(() -> new Elements(Database.getConnection()).countForFile(a)));
        assertEquals(ElementIndexer.CRASHED, parsed(a).error());
        assertNull(parsed(b).error());
        assertEquals(0, reconciler(null).convertCrashMarkers()); // element indexing off: no-op
    }
}
