// @file_purpose Tests for the parse deadline (progress callback), extractor deadline checkpoints, size/line limits, StackOverflow containment of element parsing (ticket 2453).
// @keywords ElementLimitsTest expiringAfterPolls expiringAfterChecks ParseDeadline flatC nestedClasses DEEP_NESTING StackOverflowError ElementLimits ElementIndexer fromConfig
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
import lynxindex.parsing.CElementExtractor;
import lynxindex.parsing.Element;
import lynxindex.parsing.ElementIndexer;
import lynxindex.parsing.ElementLimits;
import lynxindex.parsing.JavaElementExtractor;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TreeSitter;
import lynxindex.parsing.TsParser;
import lynxindex.parsing.TsTree;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementLimitsTest {
    @TempDir Path tempDir;
    private long projectId;
    private long rootId;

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

    private Elements.ParsedFile parsed(long fileId) throws Exception {
        return Database.read(() -> { return new Elements(Database.getConnection()).findParsed(fileId); });
    }

    private int rowCount(long fileId) throws Exception {
        return Database.read(() -> { return new Elements(Database.getConnection()).listForFile(fileId).size(); });
    }

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static String flatC(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append("#define X").append(i).append(' ').append(i).append('\n');
        sb.append("int f(int x) { return x; }\n");
        return sb.toString();
    }

    private static String functionsC(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append("int f").append(i).append("(int x) { return x + ").append(i).append("; }\n");
        return sb.toString();
    }

    // ===== native progress callback =====

    @Test
    void tinyDeadlineCancelsTheNativeParseAndLeavesTheParserReusable() {
        byte[] src = b(functionsC(5000));
        int before = TreeSitter.liveHandles();
        try (TsParser parser = TsParser.forC()) {
            // the first native poll passes, the second cancels: the cancel provably comes from the callback
            ParseDeadline.ParseTimeoutException e = assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> parser.parse(src, ParseDeadline.expiringAfterPolls(1, 7)));
            assertEquals("parse timed out after 7 ms", e.getMessage());
            // reusable after the cancel (ts_parser_reset): a full parse gives the same tree as a fresh parser
            try (TsTree again = parser.parse(src); TsTree bounded = parser.parse(src, ParseDeadline.afterMillis(60_000))) {
                assertEquals("translation_unit", again.root().type());
                assertEquals(again.root().endByte(), bounded.root().endByte());
                assertEquals(5000, again.root().namedChildren().size());
            }
            // and another cancel followed by another parse
            assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> parser.parse(src, ParseDeadline.expiringAfterPolls(0, 1)));
            try (TsTree t = parser.parse(src)) {
                assertEquals(5000, t.root().namedChildren().size());
            }
        }
        assertEquals(before, TreeSitter.liveHandles());
    }

    @Test
    void javaParserCancelsAndRecoversToo() {
        StringBuilder sb = new StringBuilder("class A {\n");
        for (int i = 0; i < 3000; i++) sb.append("  int m").append(i).append("(int x) { return x; }\n");
        byte[] src = b(sb.append("}\n").toString());
        try (TsParser parser = TsParser.forJava()) {
            assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> parser.parse(src, ParseDeadline.expiringAfterPolls(1, 5)));
            try (TsTree t = parser.parse(src, ParseDeadline.afterMillis(60_000))) {
                assertEquals("program", t.root().type());
            }
        }
    }

    @Test
    void anAlreadyExpiredDeadlineFailsBeforeParsing() {
        try (TsParser parser = TsParser.forC()) {
            assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> parser.parse(b("int x;"), ParseDeadline.ofNanos(0, 3)));
            try (TsTree t = parser.parse(b("int x;"), ParseDeadline.NONE)) {
                assertEquals("translation_unit", t.root().type());
            }
        }
    }

    // ===== extractor checkpoints =====

    @Test
    void flatFileOf40000TopLevelNodesHonoursTheDeadlineInTheCExtractor() {
        byte[] src = b(flatC(40_000));
        long t0 = System.nanoTime();
        ParseDeadline.ParseTimeoutException e = assertThrows(ParseDeadline.ParseTimeoutException.class,
            () -> CElementExtractor.extract(src, ParseDeadline.expiringAfterChecks(1000, 4321)));
        assertEquals("parse timed out after 4321 ms", e.getMessage());
        // 1000 checkpoints into the walk of 40,000 nodes: far from the full walk
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 5_000);
    }

    @Test
    void flatClassOf40000MembersHonoursTheDeadlineInTheJavaExtractor() {
        StringBuilder sb = new StringBuilder("class A {\n");
        for (int i = 0; i < 40_000; i++) sb.append("  int f").append(i).append(";\n");
        byte[] src = b(sb.append("}\n").toString());
        assertThrows(ParseDeadline.ParseTimeoutException.class,
            () -> JavaElementExtractor.extract(src, ParseDeadline.expiringAfterChecks(1000, 10)));
    }

    @Test
    void aDeadlineThatDoesNotExpireLeavesTheOutputUnchanged() {
        String c = functionsC(300) + "struct rq { int cpu; };\nenum e { A, B };\n";
        assertEquals(CElementExtractor.extract(b(c)),
            CElementExtractor.extract(b(c), ParseDeadline.afterMillis(60_000)));
        assertEquals(CElementExtractor.extract(b(c)),
            CElementExtractor.extract(b(c), ParseDeadline.expiringAfterChecks(Integer.MAX_VALUE - 1, 1)));
        String j = "package p;\n/** d */\npublic class A { int f; void m(int x) {} class B { enum E { X, Y } } }\n";
        assertEquals(JavaElementExtractor.extract(b(j)),
            JavaElementExtractor.extract(b(j), ParseDeadline.afterMillis(60_000)));
        assertFalse(JavaElementExtractor.extract(b(j)).isEmpty());
    }

    // ===== ElementIndexer: failure contract =====

    @Test
    void aTimeoutIsAPerFileFailureAndTheNextFileIsIndexed() throws Exception {
        ElementIndexer.Extractor slow = (src, d) ->
            CElementExtractor.extract(src, ParseDeadline.expiringAfterChecks(0, d.budgetMillis()));
        ElementIndexer ix = new ElementIndexer(JavaElementExtractor::extract, slow, () -> {},
            ParserRegistry::forPath, new ElementLimits(5000, 0, 0));
        long bad = fileNode("src/bad.c");
        long ok = fileNode("src/ok.java");
        assertEquals(new ElementIndexer.Failed("parse timed out after 5000 ms"),
            ix.indexFile(bad, "src/bad.c", b("int f(void) { return 1; }\n")));
        assertEquals("parse timed out after 5000 ms", parsed(bad).error());
        assertEquals(0, rowCount(bad));
        assertInstanceOf(ElementIndexer.Indexed.class, ix.indexFile(ok, "src/ok.java", b("class A { int f; }\n")));
        assertNull(parsed(ok).error());
        assertEquals(List.of(), Database.gateViolations());
    }

    @Test
    void aTimeoutWithTheRealExtractorAndAOneNanosecondBudgetIsRecordedNotThrown() throws Exception {
        // budget 1 ms is not deterministic for a tiny file, so the real C extractor gets a flat file big enough
        // that parse plus walk need far more than 1 ms
        ElementIndexer ix = new ElementIndexer(new ElementLimits(1, 0, 0), () -> {});
        long id = fileNode("src/flat.c");
        ElementIndexer.Result r = ix.indexFile(id, "src/flat.c", b(flatC(40_000)));
        assertEquals(new ElementIndexer.Failed("parse timed out after 1 ms"), r);
        assertEquals("parse timed out after 1 ms", parsed(id).error());
    }

    @Test
    void sizeLimitIsCheckedBeforeParsingAndRecorded() throws Exception {
        boolean[] ran = {false};
        ElementIndexer.Extractor spy = (src, d) -> { ran[0] = true; return List.of(); };
        ElementIndexer ix = new ElementIndexer(spy, spy, () -> {}, ParserRegistry::forPath,
            new ElementLimits(5000, 100, 0));
        long id = fileNode("src/big.c");
        byte[] big = b("int x;\n".repeat(30));
        assertEquals(new ElementIndexer.Failed("file too large for element parsing"), ix.indexFile(id, "src/big.c", big));
        assertFalse(ran[0]);
        assertEquals("file too large for element parsing", parsed(id).error());
        long small = fileNode("src/small.c");
        assertInstanceOf(ElementIndexer.Indexed.class, ix.indexFile(small, "src/small.c", b("int x;\n")));
        assertTrue(ran[0]);
    }

    @Test
    void lineLengthLimitIsRecordedAndTheBoundaryIsInclusive() throws Exception {
        ElementIndexer ix = new ElementIndexer(new ElementLimits(5000, 0, 50), () -> {});
        long id = fileNode("src/min.c");
        String longLine = "int " + "a".repeat(60) + ";\n";
        assertEquals(new ElementIndexer.Failed("line too long"), ix.indexFile(id, "src/min.c", b("int ok;\n" + longLine)));
        assertEquals("line too long", parsed(id).error());
        long edge = fileNode("src/edge.c");
        String fifty = "int " + "a".repeat(45) + ";"; // exactly 50 bytes, newline not counted
        assertEquals(50, fifty.length());
        assertInstanceOf(ElementIndexer.Indexed.class, ix.indexFile(edge, "src/edge.c", b(fifty + "\n" + fifty + "\n")));
        assertNull(parsed(edge).error());
    }

    @Test
    void aFileThatFailedALimitIsReparsedWhenItChanges() throws Exception {
        ElementIndexer strict = new ElementIndexer(new ElementLimits(5000, 0, 50), () -> {});
        long id = fileNode("src/a.c");
        assertInstanceOf(ElementIndexer.Failed.class, strict.indexFile(id, "src/a.c", b("int " + "a".repeat(80) + ";\n")));
        assertInstanceOf(ElementIndexer.Indexed.class, strict.indexFile(id, "src/a.c", b("int a;\n")));
        assertNull(parsed(id).error());
    }

    @Test
    void limitsComeFromConfigurationWithDefaults() {
        ElementLimits d = ElementLimits.fromConfig(new LynxIndexConfiguration());
        assertEquals(new ElementLimits(5000, 512 * 1024, 20_000), d);
        assertEquals(ElementLimits.DEFAULTS, d);
        LynxIndexConfiguration c = new LynxIndexConfiguration();
        c.element_parse_timeout_ms = "250";
        c.element_max_file_kb = "1";
        c.element_max_line_bytes = "0";
        assertEquals(new ElementLimits(250, 1024, 0), ElementLimits.fromConfig(c));
        c.element_parse_timeout_ms = "bogus";
        c.element_max_file_kb = "-3";
        assertEquals(new ElementLimits(5000, 512 * 1024, 0), ElementLimits.fromConfig(c));
        assertNull(new ElementLimits(0, 0, 0).violation(new byte[2_000_000]));
    }

    // ===== StackOverflowError =====

    private static String nestedClasses(int depth) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < depth; i++) sb.append("class C").append(i).append(" {\n");
        for (int i = 0; i < depth; i++) sb.append("}\n");
        return sb.toString();
    }

    @Test
    void stackOverflowIsAPerFileFailure() throws Exception {
        long direct = fileNode("src/Direct.java");
        ElementIndexer thrower = new ElementIndexer((src, d) -> { throw new StackOverflowError(); },
            CElementExtractor::extract, () -> {}, ParserRegistry::forPath, ElementLimits.DEFAULTS);
        assertEquals(new ElementIndexer.Failed(ElementIndexer.DEEP_NESTING),
            thrower.indexFile(direct, "src/Direct.java", b("class A {}")));
        assertEquals(ElementIndexer.DEEP_NESTING, parsed(direct).error());

        long wrapped = fileNode("src/Wrapped.java");
        ElementIndexer wrapper = new ElementIndexer((src, d) -> {
            throw new lynxindex.parsing.TreeSitterException("ts_node_* failed", new StackOverflowError());
        }, CElementExtractor::extract, () -> {}, ParserRegistry::forPath, ElementLimits.DEFAULTS);
        assertEquals(new ElementIndexer.Failed(ElementIndexer.DEEP_NESTING),
            wrapper.indexFile(wrapped, "src/Wrapped.java", b("class A {}")));
    }

    @Test
    void fiveThousandNestedClassesFailPerFileOnASmallStack() throws Exception {
        // run the real extraction on a small-stack thread so the overflow is deterministic; the indexer itself
        // (DB access) stays on the test thread via the extractor seam
        byte[] src = b(nestedClasses(5000));
        ElementIndexer.Extractor onSmallStack = (bytes, d) -> {
            List<Element>[] out = new List[1];
            Throwable[] err = new Throwable[1];
            Thread t = new Thread(null, () -> {
                try { out[0] = JavaElementExtractor.extract(bytes, d); } catch (Throwable e) { err[0] = e; }
            }, "small-stack", 256 * 1024);
            t.start();
            try { t.join(); } catch (InterruptedException e) { throw new IllegalStateException(e); }
            if (err[0] instanceof RuntimeException re) throw re;
            if (err[0] instanceof Error er) throw er;
            return out[0];
        };
        ElementIndexer ix = new ElementIndexer(onSmallStack, CElementExtractor::extract, () -> {},
            ParserRegistry::forPath, new ElementLimits(60_000, 0, 0));
        long id = fileNode("src/Deep.java");
        assertEquals(new ElementIndexer.Failed(ElementIndexer.DEEP_NESTING), ix.indexFile(id, "src/Deep.java", src));
        assertEquals(ElementIndexer.DEEP_NESTING, parsed(id).error());
        assertEquals(0, rowCount(id));
    }

    @Test
    void fiveThousandNestedClassesOnTheDefaultStackNeverEscapeAsAnException() throws Exception {
        long id = fileNode("src/Deep2.java");
        ElementIndexer.Result r = new ElementIndexer().indexFile(id, "src/Deep2.java", b(nestedClasses(5000)));
        assertTrue(r instanceof ElementIndexer.Indexed || r instanceof ElementIndexer.Failed, r.toString());
        assertEquals(List.of(), Database.gateViolations());
    }
}
