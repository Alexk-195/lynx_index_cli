// @file_purpose Tests for the element backfill step after reconcile (ticket 2402): first-deploy parse, parser version bump, error rows not retried, no-extractor cleanup, .h switching between C and C++, no file reads when current.
// @keywords ElementBackfillTest backfillElements elementBackfillReads elementIndexCalls elementFailures java@2 h_language parsed_files
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lynxindex.Chunks;
import lynxindex.ConsoleOutput;
import lynxindex.Database;
import lynxindex.Elements;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.NodesFts;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.SourceConfig;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.JavaElementExtractor;
import lynxindex.parsing.CppElementExtractor;
import lynxindex.parsing.ParserRegistry;
import lynxindex.refresh.DiskScanner;
import lynxindex.refresh.Reconciler;
import lynxindex.refresh.RefreshProgress;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementBackfillTest {
    @TempDir Path tempDir;
    private Path src;
    private Projects.Entry proj;

    private static final String V1 = "package p;\npublic class A {\n  void m() {}\n}\n";
    private static final ParserRegistry.Entry JAVA2 =
        new ParserRegistry.Entry("java", "tree_sitter_java", "java@2", List.of(".java"));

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

    /** One refresh core: reconcile, prune, backfill. */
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
        rec.backfillElements(disk, indexed);
        return rec;
    }

    private long nodeId(String path) throws Exception {
        return Database.read(() -> new Nodes(Database.getConnection()).listFilesByProject(proj.id()))
            .stream().filter(n -> n.path().equals(path)).findFirst().orElseThrow().id();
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

    private Elements.ParsedFile parsed(long id) throws Exception {
        return Database.read(() -> new Elements(Database.getConnection()).findParsed(id));
    }

    private String parserName(long id) throws Exception {
        long pid = parsed(id).parserId();
        return Database.read(() -> new Parsers(Database.getConnection()).findName(pid));
    }

    @Test
    void javaFileWithoutParsedRowIsBackfilled() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(null); // element support off: chunks only, no rows
        assertEquals(0, count("parsed_files"));
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.unchanged);
        assertEquals(1, rec.elementIndexCalls);
        assertEquals(1, rec.elementBackfillReads);
        assertTrue(count("elements") > 0);
        assertEquals("java@1", parserName(nodeId("src/A.java")));
    }

    @Test
    void parserVersionBumpReparsesUnchangedFile() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(new ElementIndexer());
        ElementIndexer v2 = new ElementIndexer(JavaElementExtractor::extract, () -> {},
            (path, h) -> path.endsWith(".java") ? JAVA2 : null);
        Reconciler rec = pass(v2);
        assertEquals(1, rec.unchanged);
        assertEquals(1, rec.elementIndexCalls);
        assertEquals("java@2", parserName(nodeId("src/A.java")));
        Reconciler again = pass(v2);
        assertEquals(0, again.elementIndexCalls);
        assertEquals(0, again.elementBackfillReads);
    }

    @Test
    void errorRowWithSameParserIsNotRetried() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        ElementIndexer failing = new ElementIndexer(b -> { throw new IllegalStateException("boom"); });
        Reconciler first = pass(failing);
        assertEquals(1, first.elementFailures);
        assertNotNull(parsed(nodeId("src/A.java")).error());
        Reconciler second = pass(failing);
        assertEquals(0, second.elementIndexCalls);
        assertEquals(0, second.elementBackfillReads);
        assertEquals(0, second.elementFailures);
    }

    @Test
    void backfillFailureIsCountedInElementFailures() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(null);
        Reconciler rec = pass(new ElementIndexer(b -> { throw new IllegalStateException("boom"); }));
        assertEquals(1, rec.elementIndexCalls);
        assertEquals(1, rec.elementFailures);
        assertNotNull(parsed(nodeId("src/A.java")).error());
    }

    private static final String HEADER = "struct S { int x; };\nint f(void) { return 0; }\n";

    private String parserNameOf(long fileId) throws Exception {
        Elements.ParsedFile pf = Database.read(() -> new Elements(Database.getConnection()).findParsed(fileId));
        return Database.read(() -> new Parsers(Database.getConnection()).findName(pf.parserId()));
    }

    private List<String> elementNames(long fileId) throws Exception {
        return Database.read(() -> new Elements(Database.getConnection()).listForFile(fileId)).stream()
            .map(r -> r.kind() + " " + r.qualifiedName()).toList();
    }

    @Test
    void headerSwitchedToCppIsReparsedByTheBackfill_andBackToC() throws Exception {
        Files.writeString(src.resolve("x.h"), HEADER);
        pass(new ElementIndexer());
        long id = nodeId("src/x.h");
        assertEquals("c@1", parserNameOf(id));
        assertEquals(List.of("st S", "fld S.x", "fn f(void)"), elementNames(id));

        // The registry choice changes from c to cpp (2402 rule: parser id differs -> reparse), file unchanged.
        Database.writeChunk(() -> new SourceConfig(Database.getConnection()).setHLanguage(proj.id(), "cpp"));
        Reconciler toCpp = pass(new ElementIndexer());
        assertEquals(1, toCpp.elementBackfillReads);
        assertEquals(1, toCpp.elementIndexCalls);
        assertEquals("cpp@" + CppElementExtractor.PARSER_VERSION, parserNameOf(id));
        assertEquals(List.of("st S", "fld S::x", "fn f(void)"), elementNames(id));
        assertEquals(1, count("parsed_files"));

        Reconciler again = pass(new ElementIndexer());
        assertEquals(0, again.elementBackfillReads);
        assertEquals(0, again.elementIndexCalls);

        Database.writeChunk(() -> new SourceConfig(Database.getConnection()).setHLanguage(proj.id(), ""));
        Reconciler toC = pass(new ElementIndexer());
        assertEquals(1, toC.elementBackfillReads);
        assertEquals("c@1", parserNameOf(id));
        assertEquals(List.of("st S", "fld S.x", "fn f(void)"), elementNames(id));
        assertEquals(0, pass(new ElementIndexer()).elementBackfillReads);
    }

    @Test
    void cppFilesAreIndexedOnceAndNotReadAgain_otherExtensionsUnaffectedByHLanguage() throws Exception {
        Files.writeString(src.resolve("a.cpp"), "class A { int x; };\n");
        Files.writeString(src.resolve("b.c"), "int g(void) { return 0; }\n");
        Reconciler first = pass(new ElementIndexer());
        assertEquals(2, first.elementIndexCalls);
        Database.writeChunk(() -> new SourceConfig(Database.getConnection()).setHLanguage(proj.id(), "cpp"));
        Reconciler second = pass(new ElementIndexer());
        assertEquals(0, second.elementIndexCalls); // neither .cpp nor .c depends on h_language
        assertEquals(0, second.elementBackfillReads);
        assertEquals("cpp@" + CppElementExtractor.PARSER_VERSION, parserNameOf(nodeId("src/a.cpp")));
        assertEquals("c@1", parserNameOf(nodeId("src/b.c")));
    }

    @Test
    void parserWithoutExtractorLosesRowsWithoutReadingFile() throws Exception {
        Files.writeString(src.resolve("x.h"), "int f(void) { return 0; }\n");
        pass(new ElementIndexer());
        long id = nodeId("src/x.h");
        assertEquals(1, count("parsed_files"));
        // A registry whose parser for the file has no registered extractor (a language added to the registry first).
        ParserRegistry.Entry noExtractor = new ParserRegistry.Entry("zz", "tree_sitter_zz", "zz@1", List.of(".h"));
        Reconciler rec = pass(new ElementIndexer(ParserRegistry.extractors(), () -> {}, (p, h) -> noExtractor,
            lynxindex.parsing.ElementLimits.DEFAULTS));
        assertEquals(0, count("elements"));
        assertEquals(0, count("parsed_files"));
        assertEquals(0, rec.elementBackfillReads);
        assertEquals(0, rec.elementIndexCalls);
    }

    @Test
    void cAndHeaderFilesAreIndexedOnceAndNotReadAgain() throws Exception {
        Files.writeString(src.resolve("a.c"), "int main(void) { return 0; }\n");
        Files.writeString(src.resolve("a.h"), "struct s { int x; };\n");
        Reconciler first = pass(new ElementIndexer());
        assertEquals(2, first.added);
        assertEquals(2, first.elementIndexCalls); // handled by the per-file hook
        assertEquals(0, first.elementBackfillReads);
        assertEquals(2, count("parsed_files"));
        assertEquals(3, count("elements")); // main(void), s, s.x
        Reconciler second = pass(new ElementIndexer());
        assertEquals(2, second.unchanged);
        assertEquals(0, second.elementIndexCalls);
        assertEquals(0, second.elementBackfillReads);
    }

    @Test
    void fileHandledByReconcileIsNotParsedTwice() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(1, rec.added);
        assertEquals(1, rec.elementIndexCalls);
        assertEquals(0, rec.elementBackfillReads);
    }

    @Test
    void currentRowsMeanNoWorkAndNoReads() throws Exception {
        Files.writeString(src.resolve("A.java"), V1);
        pass(new ElementIndexer());
        Reconciler rec = pass(new ElementIndexer());
        assertEquals(0, rec.elementIndexCalls);
        assertEquals(0, rec.elementBackfillReads);
    }
}
