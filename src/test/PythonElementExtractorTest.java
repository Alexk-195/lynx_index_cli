// @file_purpose Tests for PythonElementExtractor: sample elements, file-relative qualified names, parameter rule, docstrings inside the body, nesting, fields, ERROR tolerance, uniqueness over a real Python tree.
// @keywords PythonElementExtractorTest realPythonTree LYNX_REAL_TREE_DIR docstring staticmethod TYPE_CHECKING overload expiredDeadline assertUnique mergeConflictMarkers python2File notPython_throws
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lynxindex.parsing.Element;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.PythonElementExtractor;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Tag("slow")
class PythonElementExtractorTest {
    private static final String SAMPLE = """
            \"\"\"Module docstring: not an element.\"\"\"
            import os

            # Not a doc.
            def helper(a, b: int = 3, *args, c, d: str = "x", **kw) -> int:
                \"\"\"Helps.

                More text.
                \"\"\"
                def inner(x):
                    return x
                return lambda y: y

            class Client(Base, metaclass=Meta):
                '''A client.'''
                # comment, not a doc
                retries = 3
                name: str = "n"
                timeout: float

                def __init__(self, host: str, port=80):
                    self.host = host

                @property
                def url(self) -> str:
                    "The url."
                    return self.host

                @classmethod
                def make(cls, host: str) -> "Client":
                    return cls(host)

                @staticmethod
                def util(a, b):
                    pass

                async def connect(self, timeout: float = 1.0) -> None:
                    pass

                class Options:
                    def apply(self, *, strict: bool) -> None: ...
            """;

    private static List<Element> extract(String src) {
        return PythonElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(PythonElementExtractorTest::row).toList();
    }

    private static List<String> names(List<Element> es) {
        return es.stream().map(e -> e.kind() + " " + e.qualifiedName()).toList();
    }

    private static Element find(List<Element> es, String qname) {
        return es.stream().filter(e -> e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError("no element " + qname + " in " + names(es)));
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "\0" + e.qualifiedName() + "\0" + e.startLine()), "duplicate " + row(e));
        }
    }

    // ===== sample =====

    @Test
    void sample_yieldsKindsNamesRangesAndParents() {
        List<Element> es = extract(SAMPLE);
        assertEquals(List.of(
                "fn|helper(a, int, *args, c, str, **kw)|int|5-12|null",
                "fn|helper.inner(x)|null|10-11|0",
                "cls|Client|null|14-41|null",
                "fld|Client.retries|null|17-17|2",
                "fld|Client.name|null|18-18|2",
                "fld|Client.timeout|null|19-19|2",
                "mth|Client.__init__(str, port)|null|21-22|2",
                "mth|Client.url()|str|24-27|2",
                "mth|Client.make(str)|\"Client\"|29-31|2",
                "mth|Client.util(a, b)|null|33-35|2",
                "mth|Client.connect(float)|None|37-38|2",
                "cls|Client.Options|null|40-41|2",
                "mth|Client.Options.apply(*, bool)|None|41-41|11"), rows(es));
        assertUnique(es);
    }

    @Test
    void functionDocstring_comesFromTheBody_notFromAComment_andLiesInsideTheElement() {
        List<Element> es = extract(SAMPLE);
        Element h = find(es, "helper(a, int, *args, c, str, **kw)");
        assertEquals("Helps.\n\nMore text.", h.docText());
        assertEquals(6, h.docStartLine());
        assertEquals(9, h.docEndLine());
        assertTrue(h.startLine() <= h.docStartLine() && h.docEndLine() <= h.endLine());
        assertNull(find(es, "helper.inner(x)").docText()); // the comment above `def helper` is not a doc
    }

    @Test
    void classAndMethodDocstrings_andModuleDocstringIsNotAnElement() {
        List<Element> es = extract(SAMPLE);
        Element c = find(es, "Client");
        assertEquals("A client.", c.docText());
        assertEquals(15, c.docStartLine());
        assertEquals(15, c.docEndLine());
        Element u = find(es, "Client.url()");
        assertEquals("The url.", u.docText());
        assertEquals(26, u.docStartLine()); // decorator on line 24, def on 25, docstring on 26
        assertEquals(26, u.docEndLine());
        assertTrue(es.stream().noneMatch(e -> e.docText() != null && e.docText().contains("Module docstring")));
        assertNull(find(es, "Client.retries").docText()); // a comment is not a doc
    }

    // ===== names and parameters =====

    @Test
    void qualifiedNames_areFileRelative() {
        List<Element> es = extract("class A:\n    def m(self): pass\n");
        assertEquals(List.of("cls A", "mth A.m()"), names(es));
    }

    @Test
    void parameterRule_annotationElseName_defaultsDropped_markersAsWritten() {
        assertEquals("fn f(a, b, int, str)", names(extract("def f(a, b=1, c: int = 2, d: str): pass")).get(0));
        assertEquals("fn g(a, /, b, *, c)", names(extract("def g(a, /, b, *, c): ...")).get(0));
        assertEquals("fn h(*args, **kwargs)", names(extract("def h(*args, **kwargs): pass")).get(0));
        assertEquals("fn h(*int, **Any)", names(extract("def h(*args: int, **kw: Any): pass")).get(0));
        assertEquals("fn i(Dict[str, int])", names(extract("def i(x: Dict[\n    str,\n    int,\n]): pass")).get(0));
        assertEquals("fn j()", names(extract("def j(): pass")).get(0));
    }

    @Test
    void selfAndCls_areOmittedForMethods_notForFunctionsOrStaticMethods() {
        List<Element> es = extract("""
                def f(self, x): pass
                class A:
                    def m(self, x): pass
                    def k(this, x): pass
                    @classmethod
                    def c(cls, x): pass
                    @staticmethod
                    def s(self, x): pass
                    def t(self: "A", x): pass
                    def u(): pass
                """);
        assertEquals(List.of("fn f(self, x)", "cls A", "mth A.m(x)", "mth A.k(this, x)", "mth A.c(x)",
                "mth A.s(self, x)", "mth A.t(x)", "mth A.u()"), names(es));
    }

    @Test
    void returnType_isTheAnnotationOrNull_neverVoid() {
        List<Element> es = extract("def a() -> None: pass\ndef b(): pass\ndef c() -> list[int]: pass\n");
        assertEquals("None", es.get(0).returnType());
        assertNull(es.get(1).returnType());
        assertEquals("list[int]", es.get(2).returnType());
    }

    // ===== kinds and nesting =====

    @Test
    void nestedFunctionsAndClasses_haveTheEnclosingElementAsParent() {
        List<Element> es = extract("""
                def outer(a):
                    def inner(b):
                        def deepest(): pass
                    class Local:
                        def m(self): pass
                class A:
                    class B:
                        def m(self): pass
                    def meth(self):
                        def helper(): pass
                """);
        assertEquals(List.of(
                "fn|outer(a)|null|1-5|null",
                "fn|outer.inner(b)|null|2-3|0",
                "fn|outer.inner.deepest()|null|3-3|1",
                "cls|outer.Local|null|4-5|0",
                "mth|outer.Local.m()|null|5-5|3",
                "cls|A|null|6-10|null",
                "cls|A.B|null|7-8|5",
                "mth|A.B.m()|null|8-8|6",
                "mth|A.meth()|null|9-10|5",
                "fn|A.meth.helper()|null|10-10|8"), rows(es));
    }

    @Test
    void lambdasAndModuleVariablesAndInstanceAttributes_areNotElements() {
        List<Element> es = extract("""
                X = 1
                f = lambda a: a
                class A:
                    def __init__(self):
                        self.v = 1
                        w = 2
                    g = lambda self: 1
                """);
        assertEquals(List.of("cls A", "mth A.__init__()", "fld A.g"), names(es));
    }

    @Test
    void decoratedElement_startsAtTheFirstDecorator_asyncKeepsKinds() {
        List<Element> es = extract("""
                @a
                @b(1,
                   2)
                async def f(x): pass

                class A:
                    @property
                    async def p(self): pass
                """);
        assertEquals(List.of("fn|f(x)|null|1-4|null", "cls|A|null|6-8|null", "mth|A.p()|null|7-8|1"), rows(es));
    }

    @Test
    void fields_tuplesChainsAnnotationsAndNonNameTargets() {
        List<Element> es = extract("""
                class A:
                    x = 1
                    y: int = 2
                    z: int
                    a, b = 1, 2
                    (c, d) = 3, 4
                    [e, *g] = 5, 6, 7
                    h = i = 7
                    self.q = 1
                    d[0] = 1
                    n += 1
                """);
        assertEquals(List.of("cls A", "fld A.x", "fld A.y", "fld A.z", "fld A.a", "fld A.b", "fld A.c", "fld A.d",
                "fld A.e", "fld A.g", "fld A.h", "fld A.i"), names(es));
    }

    @Test
    void conditionalDefinitions_areIndexed_sameNameInBothBranchesHasDifferentKeys() {
        List<Element> es = extract("""
                if TYPE_CHECKING:
                    def cond(): pass
                else:
                    def cond(): pass

                try:
                    import json
                except ImportError:
                    def fallback(): pass

                if __name__ == "__main__":
                    def main(): pass

                class A:
                    if X:
                        def m(self): pass
                        y = 1
                """);
        assertEquals(List.of("fn|cond()|null|2-2|null", "fn|cond()|null|4-4|null", "fn|fallback()|null|9-9|null",
                "fn|main()|null|12-12|null", "cls|A|null|14-17|null", "mth|A.m()|null|16-16|4",
                "fld|A.y|null|17-17|4"), rows(es));
        assertUnique(es);
    }

    @Test
    void overloads_areDistinctByStartLine() {
        List<Element> es = extract("""
                from typing import overload

                @overload
                def f(x: int) -> int: ...
                @overload
                def f(x: str) -> str: ...
                def f(x): return x
                """);
        assertEquals(List.of("fn|f(int)|int|3-4|null", "fn|f(str)|str|5-6|null", "fn|f(x)|null|7-7|null"), rows(es));
    }

    @Test
    void definitionsInsideControlFlowOfAFunction_belongToTheFunction() {
        List<Element> es = extract("""
                def f():
                    if x:
                        def a(): pass
                    for i in y:
                        def b(): pass
                    with z:
                        def c(): pass
                    try:
                        pass
                    except E:
                        def d(): pass
                    while 1:
                        class K: pass
                """);
        assertEquals(List.of("fn f()", "fn f.a()", "fn f.b()", "fn f.c()", "fn f.d()", "cls f.K"), names(es));
        assertTrue(es.subList(1, es.size()).stream().allMatch(e -> e.parentIndex() == 0));
    }

    // ===== docstring rules =====

    @Test
    void docstring_rules() {
        List<Element> es = extract("""
                def a():
                    # leading comment
                    \"\"\"Doc after comment.\"\"\"

                def b():
                    x = 1
                    \"\"\"Not first.\"\"\"

                def c(): "one line"

                def d():
                    r'raw \\n kept'

                def e():
                    f"formatted {x}"

                def f():
                    b"bytes"

                def g():
                    "con" "cat"

                def h():
                    \"\"\"\"\"\"

                def i():
                    pass

                def j():
                    \"\"\"
                    Indented
                      more
                    back
                    \"\"\"
                """);
        assertEquals("Doc after comment.", find(es, "a()").docText());
        assertNull(find(es, "b()").docText());
        assertEquals("one line", find(es, "c()").docText());
        assertEquals(9, find(es, "c()").startLine());
        assertEquals(9, find(es, "c()").docStartLine());
        assertEquals("raw \\n kept", find(es, "d()").docText());
        assertNull(find(es, "e()").docText());
        assertNull(find(es, "f()").docText());
        assertEquals("concat", find(es, "g()").docText());
        assertNull(find(es, "h()").docText());
        assertNull(find(es, "i()").docText());
        assertEquals("Indented\n  more\nback", find(es, "j()").docText());
        Element j = find(es, "j()");
        assertEquals(j.startLine() + 1, j.docStartLine());
        assertEquals(j.startLine() + 5, j.docEndLine());
        assertEquals(j.endLine(), j.docEndLine());
        for (Element el : es) {
            if (el.docStartLine() != null) {
                assertTrue(el.startLine() <= el.docStartLine() && el.docStartLine() <= el.docEndLine()
                        && el.docEndLine() <= el.endLine(), row(el));
            }
        }
    }

    // ===== errors and limits =====

    @Test
    void emptyAndCommentOnlyFiles_yieldNothing() {
        assertTrue(extract("").isEmpty());
        assertTrue(extract("\n\n").isEmpty());
        assertTrue(extract("# only a comment\n").isEmpty());
        assertTrue(extract("\"\"\"Only a docstring.\"\"\"\nX = 1\n").isEmpty());
    }

    @Test
    void notPython_throws() {
        assertThrows(PythonElementExtractor.ExtractionException.class,
                () -> extract("{% for x in y %}\n<div class=\"a\">{{ x }}</div>\n{% endfor %}\n"));
    }

    @Test
    void mergeConflictMarkers_doNotProduceFakeFields() {
        List<Element> es = extract("""
                class A:
                    x = 1
                <<<<<<< HEAD
                    y = 2
                =======
                    z = 3
                >>>>>>> branch
                    def f(self): pass
                """);
        assertTrue(names(es).contains("cls A"));
        assertTrue(names(es).contains("fld A.x"));
        assertTrue(names(es).stream().noneMatch(n -> n.contains("HEAD") || n.contains("branch")), names(es).toString());
    }

    @Test
    void python2File_stillYieldsItsDefinitions() {
        List<Element> es = extract("""
                import os
                print "hello"
                def f(x):
                    print x
                    return x
                class A:
                    def m(self):
                        exec "code"
                """);
        assertTrue(names(es).contains("fn f(x)"), names(es).toString());
    }

    @Test
    void sameLineDuplicateKey_failsTheFile() {
        assertThrows(PythonElementExtractor.ExtractionException.class,
                () -> extract("class A:\n    x = 1; x = 2\n"));
    }

    @Test
    void expiredDeadline_aborts() {
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> PythonElementExtractor.extract(SAMPLE.getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.ofNanos(0, 7)));
        // the loops check the deadline too: the parse passes, the walk is stopped after a few checks
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> PythonElementExtractor.extract(SAMPLE.getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.expiringAfterChecks(3, 7)));
    }

    @Test
    void parserCanBeReused() {
        try (TsParser p = TsParser.forPython()) {
            assertEquals(2, PythonElementExtractor.extract(p, "def a(): pass\ndef b(): pass\n"
                    .getBytes(StandardCharsets.UTF_8)).size());
            assertEquals(1, PythonElementExtractor.extract(p, "class C: pass\n".getBytes(StandardCharsets.UTF_8)).size());
        }
        assertEquals("python@1", ParserRegistry.PYTHON.name());
        assertEquals(PythonElementExtractor.PARSER_VERSION, ParserRegistry.PYTHON_PARSER_VERSION);
    }

    // ===== real tree =====

    /**
     * Real Python tree: a directory of real sources given by the environment variable {@code LYNX_REAL_TREE_DIR} (read only;
     * hermes_agent, openhands, deepagents_code, mistral_vibe and others). Every file must extract without failure
     * and without a duplicate key.
     */
    @Test
    void realPythonTree_everyFileExtracts_keysAreUnique() throws Exception {
        String dir = System.getenv("LYNX_REAL_TREE_DIR");
        assumeTrue(dir != null && !dir.isBlank(), "skipped: set LYNX_REAL_TREE_DIR to a directory of real Python sources to run this test");
        Path root = Path.of(dir);
        assumeTrue(Files.isDirectory(root), "skipped: LYNX_REAL_TREE_DIR is not a directory: " + root);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> p.toString().endsWith(".py") && Files.isRegularFile(p)
                    && !Files.isSymbolicLink(p)).sorted().toList();
        }
        assumeTrue(files.size() > 100, "expected a large Python tree under " + root + ", found " + files.size());
        AtomicInteger totalA = new AtomicInteger();
        AtomicInteger skippedLargeA = new AtomicInteger();
        AtomicInteger emptyA = new AtomicInteger();
        long t0 = System.nanoTime();
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        RealTreeParallel.forEachFile(files, TsParser::forPython, (parser, f) -> {
            if (Files.size(f) > 512 * 1024) {
                skippedLargeA.incrementAndGet();
                return;
            }
            try {
                List<Element> es = PythonElementExtractor.extract(parser, Files.readAllBytes(f));
                assertUnique(es);
                for (int i = 0; i < es.size(); i++) {
                    Element e = es.get(i);
                    assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                    assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                    if (e.docStartLine() != null) {
                        assertTrue(e.startLine() <= e.docStartLine() && e.docStartLine() <= e.docEndLine()
                                && e.docEndLine() <= e.endLine(), f + " " + row(e));
                    }
                }
                if (es.isEmpty()) {
                    emptyA.incrementAndGet();
                }
                totalA.addAndGet(es.size());
            } catch (AssertionError | RuntimeException ex) {
                failures.add(f + ": " + ex.getMessage());
            }
        });
        int total = totalA.get();
        int skippedLarge = skippedLargeA.get();
        int empty = emptyA.get();
        System.out.println("PythonElementExtractorTest real tree " + root + ": files=" + files.size() + " skippedLarge="
                + skippedLarge + " emptyResults=" + empty + " elements=" + total + " failures=" + failures.size()
                + " ms=" + (System.nanoTime() - t0) / 1_000_000);
        failures.stream().limit(30).forEach(x -> System.out.println("  FAIL " + x));
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(total > 1000, "elements: " + total);
    }
}
