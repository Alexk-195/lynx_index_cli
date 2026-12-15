// @file_purpose Tests for ElementIndexer (ticket 2392): not applicable, Java rows with parent links, idempotence, content change, failure contract incl. forced key collision, gate check.
// @keywords ElementIndexerTest rustFileWritesElements typescriptAndTsxFilesWriteElements javascriptFileWritesElements javascript@1 typescript@1 tsx@1 indexFile NotApplicable Failed setGateCheck gateViolations forcedKeyCollision folderNodeIsRejected parsed_files collision idempotent parentId
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import lynxindex.Database;
import lynxindex.Elements;
import lynxindex.LynxIndexConfiguration;
import lynxindex.Nodes;
import lynxindex.Parsers;
import lynxindex.Projects;
import lynxindex.parsing.Element;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.CppElementExtractor;
import lynxindex.parsing.ParserRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementIndexerTest {
    @TempDir Path tempDir;

    private long projectId;
    private long rootId;

    private static final String SRC_V1 = """
            package p;
            public class A {
                int f;
                void m(int x) {}
            }
            """;
    private static final String SRC_V2 = """
            package p;
            public class A {
                void other() {}
            }
            """;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Parsers.clearCache();
        Database.setGateCheck(true);
        Database.writeChunk(() -> {
            Nodes nodes = new Nodes(Database.getConnection());
            Projects.Entry p = new Projects(Database.getConnection()).ensureWithRootNode("src", "/x", nodes);
            projectId = p.id();
            rootId = p.rootNodeId();
        });
    }

    @AfterEach
    void tearDown() {
        Database.setGateCheck(false);
        if (Database.isInitialized()) Database.close();
        Parsers.clearCache();
    }

    private long fileNode(String path) throws Exception {
        long[] id = new long[1];
        Database.writeChunk(() -> id[0] = new Nodes(Database.getConnection())
            .addOrUpdate(projectId, rootId, Nodes.TYPE_FILE, path, 10L, 1L).entry().id());
        return id[0];
    }

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private List<Elements.Row> rows(long fileId) throws Exception {
        return Database.read(() -> { return new Elements(Database.getConnection()).listForFile(fileId); });
    }

    private Elements.ParsedFile parsed(long fileId) throws Exception {
        return Database.read(() -> { return new Elements(Database.getConnection()).findParsed(fileId); });
    }

    private void assertNoViolations() {
        assertEquals(List.of(), Database.gateViolations());
    }

    @Test
    void markdownAndUnknownAreNotApplicableAndWriteNothing() throws Exception {
        long md = fileNode("src/a.md");
        long txt = fileNode("src/a.xyz");
        long noExt = fileNode("src/Makefile");
        ElementIndexer ix = new ElementIndexer();
        for (long id : new long[]{md, txt, noExt}) {
            assertInstanceOf(ElementIndexer.NotApplicable.class, ix.indexFile(id, "src/a.md", b("# h")));
            assertEquals(0, rows(id).size());
            assertNull(parsed(id));
        }
        assertEquals(0L, Database.read(() -> { return count("parsers"); }));
        assertNoViolations();
    }

    private long count(String table) throws java.sql.SQLException {
        try (var st = Database.getConnection().createStatement();
             var rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static final String C_SRC = """
            /** Doc. */
            struct rq { int cpu; };
            int f(int x) { return x; }
            """;

    @Test
    void cFileWritesElementsWithParentLinksAndTheCParserName() throws Exception {
        long id = fileNode("src/a.c");
        List<Element> expected = lynxindex.parsing.CElementExtractor.extract(b(C_SRC));
        assertEquals(new ElementIndexer.Indexed(3), new ElementIndexer().indexFile(id, "src/a.c", b(C_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("fn", rows.get(2).kind());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("c@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    @Test
    void headerFileResolvesToCByDefault() throws Exception {
        long id = fileNode("src/a.h");
        assertEquals(new ElementIndexer.Indexed(3), new ElementIndexer().indexFile(id, "src/a.h", b(C_SRC)));
    }

    @Test
    void cExtractorFailureIsRecorded_andTheJavaSeamIsNotUsedForC() throws Exception {
        long id = fileNode("src/a.c");
        ElementIndexer ix = new ElementIndexer(
            bytes -> { throw new AssertionError("java extractor must not run for C"); },
            bytes -> { throw new lynxindex.parsing.CElementExtractor.ExtractionException("boom"); },
            () -> {}, ParserRegistry::forPath);
        var r = ix.indexFile(id, "src/a.c", b(C_SRC));
        assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(((ElementIndexer.Failed) r).message().contains("boom"));
        assertEquals(0, rows(id).size());
        assertNotNull(parsed(id).error());
    }

    private static final String CPP_SRC = """
            namespace myapp {
            class Client {
            public:
                void connect(std::string host) const;
            };
            }
            void myapp::Client::connect(std::string host) const {}
            """;

    @Test
    void cppFileWritesElementsWithParentLinksAndTheCppParserName() throws Exception {
        long id = fileNode("src/a.cpp");
        List<Element> expected = lynxindex.parsing.CppElementExtractor.extract(b(CPP_SRC));
        assertEquals(new ElementIndexer.Indexed(4), new ElementIndexer().indexFile(id, "src/a.cpp", b(CPP_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("myapp::Client::connect(std::string) const", rows.get(2).qualifiedName());
        assertEquals(rows.get(1).id(), rows.get(2).parentId());
        assertNull(rows.get(3).parentId());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("cpp@" + CppElementExtractor.PARSER_VERSION, Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    @Test
    void everyCppExtensionResolvesToCpp_andHeaderFollowsTheSourceConfig() throws Exception {
        ElementIndexer ix = new ElementIndexer();
        for (String n : List.of("a.cpp", "a.cc", "a.cxx", "a.hpp", "a.hh", "a.hxx")) {
            assertEquals(ParserRegistry.CPP, ix.parserFor("src/" + n, null), n);
        }
        long id = fileNode("src/a.h");
        Database.writeChunk(() -> new lynxindex.SourceConfig(Database.getConnection()).setHLanguage(projectId, "cpp"));
        assertEquals(new ElementIndexer.Indexed(4), ix.indexFile(id, "src/a.h", b(CPP_SRC)));
        Elements.ParsedFile pf = parsed(id);
        assertEquals("cpp@" + CppElementExtractor.PARSER_VERSION, Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertEquals("myapp::Client", rows(id).get(1).qualifiedName());
        assertNoViolations();
    }

    @Test
    void cppExtractorFailureIsRecorded_andTheJavaAndCSeamsAreNotUsedForCpp() throws Exception {
        long id = fileNode("src/a.cpp");
        java.util.Map<String, ElementIndexer.Extractor> ex = new java.util.HashMap<>();
        ex.put("java", (bytes, d) -> { throw new AssertionError("java extractor must not run for C++"); });
        ex.put("c", (bytes, d) -> { throw new AssertionError("c extractor must not run for C++"); });
        ex.put("cpp", (bytes, d) -> { throw new lynxindex.parsing.CppElementExtractor.ExtractionException("boom"); });
        ElementIndexer ix = new ElementIndexer(ex, () -> {}, ParserRegistry::forPath,
            lynxindex.parsing.ElementLimits.DEFAULTS);
        var r = ix.indexFile(id, "src/a.cpp", b(CPP_SRC));
        assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(((ElementIndexer.Failed) r).message().contains("boom"));
        assertEquals(0, rows(id).size());
        assertNotNull(parsed(id).error());
    }

    private static final String GO_SRC = """
            // Package demo does things.
            package demo

            // Repo stores.
            type Repo struct {
            \tName string
            }

            // Find looks up.
            func (r *Repo) Find(q string) error { return nil }
            """;

    @Test
    void goFileWritesElementsWithParentLinksAndTheGoParserName() throws Exception {
        long id = fileNode("src/a.go");
        List<Element> expected = lynxindex.parsing.GoElementExtractor.extract(b(GO_SRC));
        assertEquals(new ElementIndexer.Indexed(4), new ElementIndexer().indexFile(id, "src/a.go", b(GO_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("demo", rows.get(0).qualifiedName());
        assertEquals("demo.Repo", rows.get(1).qualifiedName());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        assertEquals("demo.Repo.Name", rows.get(2).qualifiedName());
        assertEquals(rows.get(1).id(), rows.get(2).parentId());
        assertEquals("demo.Repo.Find(string)", rows.get(3).qualifiedName());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("go@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    @Test
    void goExtractorFailureIsRecorded_andOtherSeamsAreNotUsedForGo() throws Exception {
        long id = fileNode("src/a.go");
        java.util.Map<String, ElementIndexer.Extractor> ex = new java.util.HashMap<>();
        ex.put("java", (bytes, d) -> { throw new AssertionError("java extractor must not run for Go"); });
        ex.put("c", (bytes, d) -> { throw new AssertionError("c extractor must not run for Go"); });
        ex.put("cpp", (bytes, d) -> { throw new AssertionError("cpp extractor must not run for Go"); });
        ex.put("go", (bytes, d) -> { throw new lynxindex.parsing.GoElementExtractor.ExtractionException("boom"); });
        ElementIndexer ix = new ElementIndexer(ex, () -> {}, ParserRegistry::forPath,
            lynxindex.parsing.ElementLimits.DEFAULTS);
        var r = ix.indexFile(id, "src/a.go", b(GO_SRC));
        assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(((ElementIndexer.Failed) r).message().contains("boom"));
        assertEquals(0, rows(id).size());
        assertNotNull(parsed(id).error());
    }

    private static final String RUST_SRC = """
            /// Repo stores.
            pub struct Repo {
                name: String,
            }

            impl Repo {
                /// Find looks up.
                pub fn find(&self, q: &str) -> bool { true }
            }
            """;

    @Test
    void rustFileWritesElementsWithParentLinksAndTheRustParserName() throws Exception {
        long id = fileNode("src/a.rs");
        List<Element> expected = lynxindex.parsing.RustElementExtractor.extract(b(RUST_SRC));
        assertEquals(new ElementIndexer.Indexed(3), new ElementIndexer().indexFile(id, "src/a.rs", b(RUST_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("crate::Repo", rows.get(0).qualifiedName());
        assertNull(rows.get(0).parentId());
        assertEquals("crate::Repo::name", rows.get(1).qualifiedName());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        assertEquals("crate::Repo::find(&str)", rows.get(2).qualifiedName());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("rust@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    private static final String PY_SRC = """
            class Repo:
                \"\"\"Repo stores.\"\"\"
                name = ""

                def find(self, q: str) -> bool:
                    return True
            """;

    @Test
    void pythonFileWritesElementsWithParentLinksAndThePythonParserName() throws Exception {
        long id = fileNode("src/a.py");
        List<Element> expected = lynxindex.parsing.PythonElementExtractor.extract(b(PY_SRC));
        assertEquals(new ElementIndexer.Indexed(3), new ElementIndexer().indexFile(id, "src/a.py", b(PY_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("Repo", rows.get(0).qualifiedName());
        assertEquals("Repo stores.", rows.get(0).docText());
        assertNull(rows.get(0).parentId());
        assertEquals("Repo.name", rows.get(1).qualifiedName());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        assertEquals("Repo.find(str)", rows.get(2).qualifiedName());
        assertEquals("bool", rows.get(2).returnType());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("python@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    private static final String KT_SRC = """
            package app

            /** Repo stores. */
            class Repo(val name: String) {
                fun find(q: String): Boolean = true
            }
            """;

    @Test
    void kotlinFileWritesElementsWithParentLinksAndTheKotlinParserName() throws Exception {
        long id = fileNode("src/a.kt");
        List<Element> expected = lynxindex.parsing.KotlinElementExtractor.extract(b(KT_SRC));
        assertEquals(new ElementIndexer.Indexed(5), new ElementIndexer().indexFile(id, "src/a.kt", b(KT_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("app", rows.get(0).qualifiedName());
        assertEquals("app.Repo", rows.get(1).qualifiedName());
        assertEquals("Repo stores.", rows.get(1).docText());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        assertEquals("app.Repo.constructor(String)", rows.get(2).qualifiedName());
        assertEquals("app.Repo.name", rows.get(3).qualifiedName());
        assertEquals("app.Repo.find(String)", rows.get(4).qualifiedName());
        assertEquals("Boolean", rows.get(4).returnType());
        assertEquals(rows.get(1).id(), rows.get(4).parentId());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("kotlin@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    private static final String JS_SRC = """
            /** Repo stores. */
            export class Repo {
                name = "";
                find(q, limit = 10) { return true; }
            }
            """;

    @Test
    void javascriptFileWritesElementsWithParentLinksAndTheJavascriptParserName() throws Exception {
        long id = fileNode("src/a.mjs");
        List<Element> expected = lynxindex.parsing.JavaScriptElementExtractor.extract(b(JS_SRC));
        assertEquals(new ElementIndexer.Indexed(3), new ElementIndexer().indexFile(id, "src/a.mjs", b(JS_SRC)));
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        assertEquals("Repo", rows.get(0).qualifiedName());
        assertEquals("Repo stores.", rows.get(0).docText());
        assertEquals("Repo.name", rows.get(1).qualifiedName());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        assertEquals("Repo.find(q, limit)", rows.get(2).qualifiedName());
        assertNull(rows.get(2).returnType());
        Elements.ParsedFile pf = parsed(id);
        assertNull(pf.error());
        assertEquals("javascript@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    private static final String TS_SRC = """
            /** A repo. */
            export class Repo {
                name: string;
                find(q: string): boolean { return true; }
            }
            """;

    private static final String TSX_SRC = """
            export const Hello = (p: { n: string }): JSX.Element => <b>{p.n}</b>;
            """;

    @Test
    void typescriptAndTsxFilesWriteElementsAndTheirOwnParserNames() throws Exception {
        long ts = fileNode("src/a.ts");
        assertEquals(new ElementIndexer.Indexed(3), new ElementIndexer().indexFile(ts, "src/a.ts", b(TS_SRC)));
        List<Elements.Row> rows = rows(ts);
        assertEquals("Repo", rows.get(0).qualifiedName());
        assertEquals("Repo.name", rows.get(1).qualifiedName());
        assertEquals(rows.get(0).id(), rows.get(1).parentId());
        assertEquals("Repo.find(string)", rows.get(2).qualifiedName());
        Elements.ParsedFile pf = parsed(ts);
        assertNull(pf.error());
        assertEquals("typescript@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));

        long tsx = fileNode("src/App.tsx");
        assertEquals(new ElementIndexer.Indexed(1), new ElementIndexer().indexFile(tsx, "src/App.tsx", b(TSX_SRC)));
        assertEquals("Hello({ n: string })", rows(tsx).get(0).qualifiedName());
        Elements.ParsedFile pf2 = parsed(tsx);
        assertNull(pf2.error());
        assertEquals("tsx@1", Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf2.parserId()); }));
        assertNoViolations();
    }

    @Test
    void jsxInAPlainTsFileDoesNotFailTheFile_butTheTsxGrammarIsUsedForTsx() throws Exception {
        long ts = fileNode("src/b.ts");
        assertEquals(new ElementIndexer.Indexed(1), new ElementIndexer().indexFile(ts, "src/b.ts", b("export function f() {}\nconst x = <div/>;\n")));
        long tsx = fileNode("src/B.tsx");
        assertEquals(new ElementIndexer.Indexed(1), new ElementIndexer().indexFile(tsx, "src/B.tsx", b("export function f() {}\nconst x = <div/>;\n")));
    }

    @Test
    void typescriptExtractorFailureIsRecordedAndTsxHasItsOwnExtractor() throws Exception {
        long id = fileNode("src/a.ts");
        java.util.Map<String, ElementIndexer.Extractor> ex = new java.util.HashMap<>();
        ex.put("tsx", (bytes, d) -> { throw new AssertionError("tsx extractor must not run for .ts"); });
        ex.put("typescript", (bytes, d) -> { throw new lynxindex.parsing.TypeScriptElementExtractor.ExtractionException("boom"); });
        ElementIndexer ix = new ElementIndexer(ex, () -> {}, ParserRegistry::forPath,
            lynxindex.parsing.ElementLimits.DEFAULTS);
        var r = ix.indexFile(id, "src/a.ts", b(TS_SRC));
        assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(((ElementIndexer.Failed) r).message().contains("boom"));
        assertEquals(0, rows(id).size());
        assertNotNull(parsed(id).error());
    }

    @Test
    void rustExtractorFailureIsRecorded() throws Exception {
        long id = fileNode("src/a.rs");
        java.util.Map<String, ElementIndexer.Extractor> ex = new java.util.HashMap<>();
        ex.put("go", (bytes, d) -> { throw new AssertionError("go extractor must not run for Rust"); });
        ex.put("rust", (bytes, d) -> { throw new lynxindex.parsing.RustElementExtractor.ExtractionException("boom"); });
        ElementIndexer ix = new ElementIndexer(ex, () -> {}, ParserRegistry::forPath,
            lynxindex.parsing.ElementLimits.DEFAULTS);
        var r = ix.indexFile(id, "src/a.rs", b(RUST_SRC));
        assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(((ElementIndexer.Failed) r).message().contains("boom"));
        assertEquals(0, rows(id).size());
        assertNotNull(parsed(id).error());
    }

    @Test
    void fileWhoseParserIsNowNoneLosesItsRows() throws Exception {
        long id = fileNode("src/A.java");
        ElementIndexer ix = new ElementIndexer();
        assertInstanceOf(ElementIndexer.Indexed.class, ix.indexFile(id, "src/A.java", b(SRC_V1)));
        assertFalse(rows(id).isEmpty());
        // Same node now seen under a path with no parser.
        assertInstanceOf(ElementIndexer.NotApplicable.class, ix.indexFile(id, "src/A.txt", b(SRC_V1)));
        assertEquals(0, rows(id).size());
        assertNull(parsed(id));
        assertNoViolations();
    }

    @Test
    void javaFileWritesElementsWithParentLinks() throws Exception {
        long id = fileNode("src/A.java");
        List<Element> expected = lynxindex.parsing.JavaElementExtractor.extract(b(SRC_V1));
        var r = new ElementIndexer().indexFile(id, "src/A.java", b(SRC_V1));
        assertEquals(new ElementIndexer.Indexed(expected.size()), r);
        List<Elements.Row> rows = rows(id);
        assertEquals(expected.size(), rows.size());
        for (int i = 0; i < expected.size(); i++) {
            Element e = expected.get(i);
            Elements.Row row = rows.get(i);
            assertEquals(e.kind(), row.kind());
            assertEquals(e.qualifiedName(), row.qualifiedName());
            assertEquals(e.returnType(), row.returnType());
            assertEquals(e.startLine(), row.startLine());
            assertEquals(e.endLine(), row.endLine());
            if (e.parentIndex() == null) assertNull(row.parentId());
            else assertEquals(rows.get(e.parentIndex()).id(), row.parentId());
        }
        assertTrue(expected.stream().anyMatch(e -> e.parentIndex() != null));
        Elements.ParsedFile pf = parsed(id);
        assertNotNull(pf);
        assertNull(pf.error());
        assertEquals(ParserRegistry.JAVA.name(),
            Database.read(() -> { return new Parsers(Database.getConnection()).findName(pf.parserId()); }));
        assertNoViolations();
    }

    @Test
    void rerunOnUnchangedContentKeepsRowCount() throws Exception {
        long id = fileNode("src/A.java");
        ElementIndexer ix = new ElementIndexer();
        ix.indexFile(id, "src/A.java", b(SRC_V1));
        List<Elements.Row> first = rows(id);
        ix.indexFile(id, "src/A.java", b(SRC_V1));
        List<Elements.Row> second = rows(id);
        assertEquals(first.size(), second.size());
        assertEquals(first.stream().map(Elements.Row::qualifiedName).toList(),
            second.stream().map(Elements.Row::qualifiedName).toList());
        assertEquals(1L, Database.read(() -> { return count("parsed_files"); }));
    }

    @Test
    void contentChangeReplacesRows() throws Exception {
        long id = fileNode("src/A.java");
        ElementIndexer ix = new ElementIndexer();
        ix.indexFile(id, "src/A.java", b(SRC_V1));
        ix.indexFile(id, "src/A.java", b(SRC_V2));
        List<String> names = rows(id).stream().map(Elements.Row::qualifiedName).toList();
        assertTrue(names.stream().anyMatch(n -> n.contains("other")), names.toString());
        assertTrue(names.stream().noneMatch(n -> n.contains("A.m(")), names.toString());
    }

    @Test
    void extractorExceptionFailsTheFileAndClearsElements() throws Exception {
        long id = fileNode("src/A.java");
        new ElementIndexer().indexFile(id, "src/A.java", b(SRC_V1));
        assertFalse(rows(id).isEmpty());
        ElementIndexer bad = new ElementIndexer(bytes -> { throw new IllegalStateException("boom"); });
        var r = bad.indexFile(id, "src/A.java", b(SRC_V2));
        ElementIndexer.Failed f = assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(f.message().contains("src/A.java") && f.message().contains("boom"), f.message());
        assertEquals(0, rows(id).size());
        assertEquals(f.message(), parsed(id).error());
        assertNoViolations();
    }

    @Test
    void unparsableJavaIsReportedAsFailureByTheRealExtractor() throws Exception {
        long id = fileNode("src/A.java");
        var r = new ElementIndexer().indexFile(id, "src/A.java", b("@@@ ### !!!"));
        assertInstanceOf(ElementIndexer.Failed.class, r);
        assertNotNull(parsed(id).error());
    }

    @Test
    void forcedKeyCollisionRollsBackAndRecordsFailure() throws Exception {
        long id = fileNode("src/A.java");
        // Good rows first, so we can see them removed by the failure state.
        new ElementIndexer().indexFile(id, "src/A.java", b(SRC_V1));
        Parsers.clearCache();
        Element e = new Element("mth", "A.dup()", "void", 3, 3, null, null, null, null);
        ElementIndexer dup = new ElementIndexer(bytes -> List.of(e, e));
        var r = dup.indexFile(id, "src/A.java", b(SRC_V2));
        ElementIndexer.Failed f = assertInstanceOf(ElementIndexer.Failed.class, r);
        assertTrue(f.message().contains("src/A.java"), f.message());
        assertTrue(f.message().contains("mth A.dup() @3"), f.message());
        assertEquals(0, rows(id).size());
        assertEquals(f.message(), parsed(id).error());
        assertNoViolations();
    }

    @Test
    void collisionOnFirstEverParserUseDoesNotLeaveAStaleParserCache() throws Exception {
        long id = fileNode("src/A.java");
        Element e = new Element("mth", "A.dup()", "void", 3, 3, null, null, null, null);
        assertInstanceOf(ElementIndexer.Failed.class,
            new ElementIndexer(bytes -> List.of(e, e)).indexFile(id, "src/A.java", b(SRC_V1)));
        // A later success must reference an existing parsers row (FK enforced).
        assertInstanceOf(ElementIndexer.Indexed.class, new ElementIndexer().indexFile(id, "src/A.java", b(SRC_V1)));
        assertNull(parsed(id).error());
    }

    @Test
    void folderNodeIsRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> new ElementIndexer().indexFile(rootId, "src/A.java", b(SRC_V1)));
        assertThrows(IllegalArgumentException.class,
            () -> new ElementIndexer().indexFile(99999L, "src/A.java", b(SRC_V1)));
    }
}
