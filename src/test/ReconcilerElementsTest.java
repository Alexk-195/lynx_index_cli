// @file_purpose Tests for element indexing inside Reconciler (ticket 2401): add, change, metadata-only, prune cascade, failure counting, disabled run, no open transaction at indexFile.
// @keywords ReconcilerElementsTest elementIndexCalls elementFailures metadata-only prune cascade parsed_files elements isTransactionOpen gateViolations Reconciler indexFile
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lynxindex.ConsoleOutput;
import lynxindex.Chunks;
import lynxindex.Database;
import lynxindex.Elements;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.JavaElementExtractor;
import lynxindex.refresh.DiskScanner;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import lynxindex.refresh.RefreshResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReconcilerElementsTest {
    @TempDir Path tempDir;
    private Path src;
    private Projects.Entry proj;

    private static final String V1 = "package p;\npublic class A {\n  void m() {}\n}\n";
    private static final String V2 = "package p;\npublic class A {\n  void other() {}\n  int f;\n}\n";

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

    /** One reconcile + prune pass over the files currently in {@code src}. */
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
        ConsoleOutput console = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream()), false);
        Reconciler rec = new Reconciler(new Nodes(c), new Chunks(c), new NodesFts(c), proj, console,
            new RefreshProgress(console, null), () -> {}, indexer);
        rec.reconcile(disk, indexed);
        rec.prune(disk, indexed);
        return rec;
    }

    private long nodeId(String path) throws Exception {
        return Database.read(() -> new Nodes(Database.getConnection()).listFilesByProject(proj.id()))
            .stream().filter(n -> n.path().equals(path)).findFirst().orElseThrow().id();
    }

    private List<Elements.Row> rows(long id) throws Exception {
        return Database.read(() -> new Elements(Database.getConnection()).listForFile(id));
    }

    private long count(String table) throws Exception {
        return Database.read(() -> {
            try (var st = Database.getConnection().createStatement();
                 var rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    @Test
    void addedJavaFileGetsElements() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.added);
        assertEquals(1, rec.elementIndexCalls);
        assertEquals(0, rec.elementFailures);
        long id = nodeId("src/A.java");
        assertEquals(JavaElementExtractor.extract(V1.getBytes()).size(), rows(id).size());
        assertTrue(rows(id).stream().anyMatch(r -> r.qualifiedName().endsWith("A")));
    }

    @Test
    void changedJavaFileReplacesElements() throws Exception {
        Path f = src.resolve("A.java");
        Files.writeString(f, V1);
        pass(new ElementIndexer());
        Files.writeString(f, V2);
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5000));
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.updated);
        assertEquals(1, rec.elementIndexCalls);
        List<Elements.Row> rows = rows(nodeId("src/A.java"));
        assertEquals(JavaElementExtractor.extract(V2.getBytes()).size(), rows.size());
        assertTrue(rows.stream().anyMatch(r -> r.qualifiedName().contains("other")));
        assertTrue(rows.stream().noneMatch(r -> r.qualifiedName().contains(".m(")));
    }

    @Test
    void metadataOnlyChangeDoesNotCallIndexer() throws Exception {
        Path f = src.resolve("A.java");
        Files.writeString(f, V1);
        pass(new ElementIndexer());
        Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 9000));
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.metadataOnly);
        assertEquals(0, rec.elementIndexCalls);
        assertFalse(rows(nodeId("src/A.java")).isEmpty());
    }

    @Test
    void unchangedFileDoesNotCallIndexer() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(new ElementIndexer());
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.unchanged);
        assertEquals(0, rec.elementIndexCalls);
    }

    @Test
    void removedFileCascadesToParsedFilesAndElements() throws Exception {
        Path f = src.resolve("A.java");
        Files.writeString(f, V1);
        pass(new ElementIndexer());
        assertTrue(count("elements") > 0);
        assertEquals(1, count("parsed_files"));
        Files.delete(f);
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.removed);
        assertEquals(0, rec.elementIndexCalls);
        assertEquals(0, count("elements"));
        assertEquals(0, count("parsed_files"));
    }

    @Test
    void failedExtractionIsCountedAndChunksStay() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        Files.writeString(src.resolve("B.java"), V2);
        ElementIndexer failing = new ElementIndexer(bytes -> {
            String s = new String(bytes);
            if (s.contains("other")) throw new IllegalStateException("boom");
            return JavaElementExtractor.extract(bytes);
        });
        Reconciler rec = pass(failing);
        assertEquals(2, rec.added);
        assertEquals(2, rec.elementIndexCalls);
        assertEquals(1, rec.elementFailures);
        long bad = nodeId("src/B.java");
        assertEquals(0, rows(bad).size());
        var parsed = Database.read(() -> new Elements(Database.getConnection()).findParsed(bad));
        assertNotNull(parsed.error());
        assertTrue(parsed.error().contains("boom"));
        assertFalse(rows(nodeId("src/A.java")).isEmpty());
        assertTrue(count("chunks") >= 2);
    }

    @Test
    void refreshResultCarriesElementFailuresSeparately() {
        RefreshResult r = new RefreshResult("s", true, null, 3, 3, 0, 0, 0, 0, false, 2);
        assertEquals(2, r.elementFailures());
        assertEquals(0, new RefreshResult("s", true, null, 1, 1, 0, 0, 0, 0).elementFailures());
        assertEquals(0, RefreshResult.failure("s", "e").elementFailures());
    }

    @Test
    void nullIndexerSkipsElementsWholeRun() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        Reconciler rec = pass(null);
        assertEquals(1, rec.added);
        assertEquals(0, rec.elementIndexCalls);
        assertEquals(0, count("elements"));
        assertEquals(0, count("parsed_files"));
    }

    @Test
    void indexerRunsOutsideAnyOpenTransaction() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        List<Boolean> seen = new ArrayList<>();
        ElementIndexer probe = new ElementIndexer(bytes -> {
            seen.add(!Database.isTransactionOpen());
            return JavaElementExtractor.extract(bytes);
        });
        pass(probe);
        assertEquals(List.of(true), seen);
        assertEquals(List.of(), Database.gateViolations());
    }
}
