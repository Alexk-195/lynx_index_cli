// @file_purpose Tests for GoElementExtractor: sample elements, qualified names of methods and generics, init functions, doc comment rules, ERROR tolerance, uniqueness over a real Go tree.
// @keywords GoElementExtractorTest realGoTree LYNX_REAL_TREE_DIR pointerReceiver genericReceiver variadic groupedParams embeddedField interfaceMethod nolint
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
import lynxindex.parsing.GoElementExtractor;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

class GoElementExtractorTest {
    private static final String SAMPLE = """
            // Package store keeps things.
            package store

            import "errors"

            // Repo is a repository.
            type Repo struct {
            \t// Name is the name.
            \tName string
            \tcount int
            }

            // Finder finds.
            type Finder interface {
            \t// Find looks up.
            \tFind(q string) (int, error)
            \tClose()
            }

            // New makes a repo.
            func New(name string) *Repo {
            \treturn &Repo{Name: name}
            }

            // Find looks up a key.
            func (r *Repo) Find(q string) (int, error) {
            \treturn 0, errors.New(q)
            }
            """;

    private static List<Element> extract(String src) {
        return GoElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(GoElementExtractorTest::row).toList();
    }

    private static List<String> names(List<Element> es) {
        return es.stream().map(e -> e.kind() + " " + e.qualifiedName()).toList();
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + row(e));
        }
    }

    // ===== sample =====

    @Test
    void sample_packageStructInterfaceFunctionMethod() {
        List<Element> es = extract(SAMPLE);
        assertEquals(List.of(
                "ns|store|null|2-2|null",
                "st|store.Repo|null|7-11|0",
                "fld|store.Repo.Name|null|9-9|1",
                "fld|store.Repo.count|null|10-10|1",
                "ifc|store.Finder|null|14-18|0",
                "mth|store.Finder.Find(string)|(int, error)|16-16|4",
                "mth|store.Finder.Close()|void|17-17|4",
                "fn|store.New(string)|*Repo|21-23|0",
                "mth|store.Repo.Find(string)|(int, error)|26-28|0"), rows(es));
    }

    @Test
    void sample_docsAreTakenFromTheSlashSlashLinesAbove() {
        List<Element> es = extract(SAMPLE);
        assertEquals("Package store keeps things.", es.get(0).docText());
        assertEquals(1, es.get(0).docStartLine());
        assertEquals("Repo is a repository.", es.get(1).docText());
        assertEquals(6, es.get(1).docStartLine());
        assertEquals(6, es.get(1).docEndLine());
        assertEquals("Name is the name.", es.get(2).docText());
        assertNull(es.get(3).docText());
        assertEquals("Finder finds.", es.get(4).docText());
        assertEquals("Find looks up.", es.get(5).docText());
        assertNull(es.get(6).docText());
        assertEquals("New makes a repo.", es.get(7).docText());
        assertEquals("Find looks up a key.", es.get(8).docText());
        assertEquals(25, es.get(8).docStartLine());
        assertEquals(25, es.get(8).docEndLine());
    }

    // ===== qualified names =====

    @Test
    void methods_pointerAndValueReceiverGiveTheSameName_genericReceiverDropsTypeArguments() {
        List<Element> es = extract("""
                package p
                func (r *Repo) A(x int) {}
                func (r Repo) B(x int) {}
                func (Repo) C() {}
                func (r *Box[T]) D(v T) T { return v }
                func (b Pair[K, V]) E() {}
                func (r (*Repo)) F() {}
                """);
        assertEquals(List.of("ns p", "mth p.Repo.A(int)", "mth p.Repo.B(int)", "mth p.Repo.C()", "mth p.Box.D(T)",
                "mth p.Pair.E()", "mth p.Repo.F()"), names(es));
        assertEquals("T", es.get(4).returnType());
        assertEquals("void", es.get(3).returnType());
    }

    @Test
    void parameters_typesAsWritten_groupedRepeatTheType_variadic_unnamed_functionTypes() {
        List<Element> es = extract("""
                package p
                func A(a, b int, c string) {}
                func B(prefix string, rest ...string) {}
                func C(int, string) {}
                func D(f func(a int) (string, error), m map[string][]int, p *pkg.T, ch <-chan int) {}
                func E(x interface{ M() }, y struct{ A int }) {}
                func F(
                \ta int,
                \tb ...any,
                ) {}
                func G() {}
                """);
        assertEquals(List.of("ns p", "fn p.A(int, int, string)", "fn p.B(string, ...string)", "fn p.C(int, string)",
                "fn p.D(func(a int) (string, error), map[string][]int, *pkg.T, <-chan int)",
                "fn p.E(interface{ M() }, struct{ A int })", "fn p.F(int, ...any)", "fn p.G()"), names(es));
    }

    @Test
    void genericFunction_typeParametersAreNotPartOfTheName() {
        List<Element> es = extract("""
                package p
                func Map[T, U any](xs []T, f func(T) U) []U { return nil }
                """);
        assertEquals("p.Map([]T, func(T) U)", es.get(1).qualifiedName());
        assertEquals("[]U", es.get(1).returnType());
    }

    @Test
    void returnType_isTheSourceText() {
        List<Element> es = extract("""
                package p
                func A() {}
                func B() error { return nil }
                func C() (int, error) { return 0, nil }
                func D() (n int, err error) { return }
                func E() (
                \tint,
                \terror,
                ) { return 0, nil }
                func F() func(int) string { return nil }
                """);
        assertEquals(List.of("void", "error", "(int, error)", "(n int, err error)", "(int, error,)",
                "func(int) string"), es.stream().skip(1).map(Element::returnType).toList());
    }

    @Test
    void packageName_isThePackageClauseNotThePath_noClauseNoPrefix() {
        assertEquals(List.of("ns main", "fn main.main()"), names(extract("package main\nfunc main() {}\n")));
        assertEquals(List.of("fn f()"), names(extract("func f() {}\n")));
        assertEquals("fn p_test.TestX(*testing.T)", names(extract("package p_test\nfunc TestX(t *testing.T) {}\n")).get(1));
    }

    // ===== init =====

    @Test
    void severalInitFunctions_areDistinctByStartLine_withoutNumbering() {
        List<Element> es = extract("""
                package p
                func init() {}
                func init() {
                \tx := 1
                \t_ = x
                }
                """);
        assertEquals(List.of("ns p", "fn p.init()", "fn p.init()"), names(es));
        assertEquals(2, es.get(1).startLine());
        assertEquals(3, es.get(2).startLine());
        assertUnique(es);
    }

    @Test
    void twoDeclarationsOfOneNameOnTheSameLine_failTheFile() {
        assertThrows(GoElementExtractor.ExtractionException.class,
                () -> extract("package p\nfunc init() {}; func init() {}\n"));
    }

    // ===== types =====

    @Test
    void namedTypesThatAreNeitherStructNorInterface_andAliases_areNotElements_butTheirMethodsAre() {
        List<Element> es = extract("""
                package p
                type ID int
                type Handler func(int) error
                type Set[T comparable] map[T]struct{}
                type Alias = string
                type Same = Repo
                type Repo struct{}
                func (i ID) String() string { return "" }
                const C = 1
                var V = 2
                """);
        assertEquals(List.of("ns p", "st p.Repo", "mth p.ID.String()"), names(es));
        assertEquals(0, es.get(2).parentIndex());
    }

    @Test
    void genericStructAndInterface_typeParametersNotInTheName() {
        List<Element> es = extract("""
                package p
                type Box[T any] struct {
                \tV T
                }
                type Getter[T any] interface {
                \tGet() T
                }
                """);
        assertEquals(List.of("ns p", "st p.Box", "fld p.Box.V", "ifc p.Getter", "mth p.Getter.Get()"), names(es));
        assertEquals("T", es.get(4).returnType());
    }

    @Test
    void parenthesizedTypeBlock_eachSpecHasItsOwnRangeAndDoc() {
        List<Element> es = extract("""
                package p

                // Types.
                type (
                \t// A is a.
                \tA struct{ X int }

                \tB interface{ M() }

                \tC int
                )

                // Solo has a group doc.
                type (
                \tSolo struct{}
                )
                """);
        assertEquals(List.of("ns p", "st p.A", "fld p.A.X", "ifc p.B", "mth p.B.M()", "st p.Solo"), names(es));
        assertEquals("A is a.", es.get(1).docText());
        assertEquals(6, es.get(1).startLine());
        assertEquals(6, es.get(1).endLine());
        assertNull(es.get(3).docText());
        assertEquals("Solo has a group doc.", es.get(5).docText());
    }

    @Test
    void multiLineStruct_rangeStartsAtTheTypeKeyword() {
        List<Element> es = extract("package p\n\ntype S struct {\n\tA int\n}\n");
        assertEquals(3, es.get(1).startLine());
        assertEquals(5, es.get(1).endLine());
    }

    // ===== fields and interface methods =====

    @Test
    void fields_groupedNamesAreSeparate_embeddedAreNamedByTheirType_blankSkipped() {
        List<Element> es = extract("""
                package p
                type S struct {
                \tA, B int
                \tsync.Mutex
                \t*Base
                \tio.Reader
                \tGen[int]
                \t_ int
                \tC string `json:"c"` // trailing
                }
                """);
        assertEquals(List.of("ns p", "st p.S", "fld p.S.A", "fld p.S.B", "fld p.S.Mutex", "fld p.S.Base",
                "fld p.S.Reader", "fld p.S.Gen", "fld p.S.C"), names(es));
        assertNull(es.get(8).docText());
        assertEquals(es.get(2).startLine(), es.get(3).startLine());
    }

    @Test
    void anonymousStructField_membersHangUnderTheField() {
        List<Element> es = extract("""
                package p
                type S struct {
                \tcfg struct {
                \t\tX int
                \t\tY int
                \t}
                }
                """);
        assertEquals(List.of("ns p", "st p.S", "fld p.S.cfg", "fld p.S.cfg.X", "fld p.S.cfg.Y"), names(es));
        assertEquals(2, es.get(3).parentIndex());
        assertEquals(1, es.get(2).parentIndex());
    }

    @Test
    void interface_methodsAreElements_embeddedInterfacesAndTypeSetsAreNot() {
        List<Element> es = extract("""
                package p
                type I interface {
                \tfmt.Stringer
                \tio.Reader
                \t~int | ~string
                \tDo(a, b int, rest ...string) error
                }
                """);
        assertEquals(List.of("ns p", "ifc p.I", "mth p.I.Do(int, int, ...string)"), names(es));
        assertEquals("error", es.get(2).returnType());
        assertEquals(1, es.get(2).parentIndex());
    }

    @Test
    void localTypesAndFunctionLiterals_areNotElements() {
        List<Element> es = extract("""
                package p
                func F() {
                \ttype local struct{ A int }
                \tg := func(x int) {}
                \t_ = g
                }
                var h = func() {}
                """);
        assertEquals(List.of("ns p", "fn p.F()"), names(es));
    }

    // ===== doc comments =====

    @Test
    void doc_blankLineBreaksTheAttachment() {
        List<Element> es = extract("""
                package p

                // Detached.

                func A() {}

                // Attached.
                func B() {}
                """);
        assertNull(es.get(1).docText());
        assertEquals("Attached.", es.get(2).docText());
    }

    @Test
    void doc_multiLineRunIsOneDoc_withRangeAndIndentationKept() {
        List<Element> es = extract("""
                package p

                // First line.
                //
                //   indented
                // last
                func A() {}
                """);
        Element a = es.get(1);
        assertEquals("First line.\n\n  indented\nlast", a.docText());
        assertEquals(3, a.docStartLine());
        assertEquals(6, a.docEndLine());
        assertEquals(7, a.startLine());
    }

    @Test
    void doc_blockCommentsAreNeverDocs_andBreakTheRun() {
        List<Element> es = extract("""
                package p

                /* Block doc. */
                func A() {}

                // line
                /* block */
                func B() {}

                /*
                 * long
                 */
                func C() {}
                """);
        assertNull(es.get(1).docText());
        assertNull(es.get(2).docText());
        assertNull(es.get(3).docText());
    }

    @Test
    void doc_directivesStayInTheRunButNotInTheText() {
        List<Element> es = extract("""
                package p

                // A does things.
                //go:noinline
                //nolint:errcheck
                func A() {}

                //go:generate stringer -type=X
                func B() {}

                // C has a space nolint.
                // nolint
                //nolint
                func C() {}

                //go:noinline
                // D follows a directive.
                func D() {}
                """);
        assertEquals("A does things.", es.get(1).docText());
        assertEquals(3, es.get(1).docStartLine());
        assertEquals(5, es.get(1).docEndLine());
        assertNull(es.get(2).docText());
        assertNull(es.get(2).docStartLine());
        assertEquals("C has a space nolint.\nnolint\nnolint", es.get(3).docText());
        assertEquals("D follows a directive.", es.get(4).docText());
        assertEquals(16, es.get(4).docStartLine());
        assertEquals(17, es.get(4).docEndLine());
    }

    @Test
    void doc_trailingCommentOfThePreviousDeclarationIsNotADoc() {
        List<Element> es = extract("""
                package p
                type S struct {
                \tA int // about A
                \tB int
                \t// about C
                \tC int
                }
                var x int // trailing x
                func F() {}
                """);
        assertNull(es.get(3).docText());
        assertEquals("about C", es.get(4).docText());
        assertNull(es.get(5).docText());
    }

    @Test
    void doc_fileHeaderSeparatedByABlankLineIsNotThePackageDoc() {
        List<Element> es = extract("""
                // Copyright 2026 X.

                // Package p is documented.
                package p
                """);
        assertEquals("Package p is documented.", es.get(0).docText());
        assertEquals(3, es.get(0).docStartLine());
        assertNull(extract("// Copyright\n\npackage p\n").get(0).docText());
        assertNull(extract("//go:build linux\n\npackage p\n").get(0).docText());
    }

    // ===== errors, empty files =====

    @Test
    void syntaxError_keepsElementsOutsideIt() {
        List<Element> es = extract("""
                package p
                func A() {}
                func B( {
                func C() {}
                type S struct { A int }
                """);
        assertTrue(names(es).contains("fn p.A()"), names(es).toString());
        assertTrue(names(es).contains("st p.S") || names(es).contains("fn p.C()"), names(es).toString());
    }

    @Test
    void unparsableFile_throws() {
        assertThrows(GoElementExtractor.ExtractionException.class, () -> extract("@@@ ### not go\n"));
    }

    @Test
    void emptyPackageOnlyAndCommentOnlyFiles_yieldNothingOrJustThePackage() {
        assertEquals(List.of(), extract(""));
        assertEquals(List.of(), extract("// only a comment\n"));
        assertEquals(List.of("ns p"), names(extract("package p\n")));
    }

    @Test
    void utf8Content_linesStayCorrect() {
        List<Element> es = extract("package p\n// ä ö ü € doc\nfunc Ü() string { return \"äöü\" }\n");
        assertEquals("fn p.Ü()", names(es).get(1));
        assertEquals(3, es.get(1).startLine());
        assertEquals("ä ö ü € doc", es.get(1).docText());
    }

    // ===== infrastructure =====

    @Test
    void expiredDeadline_failsBeforeParsing() {
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> GoElementExtractor.extract(SAMPLE.getBytes(StandardCharsets.UTF_8), ParseDeadline.ofNanos(0, 5)));
    }

    @Test
    void extractorChecksTheDeadlineInItsLoops() {
        StringBuilder sb = new StringBuilder("package p\n");
        for (int i = 0; i < 20_000; i++) {
            sb.append("func f").append(i).append("(a int) int { return a }\n");
        }
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> GoElementExtractor.extract(sb.toString().getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.expiringAfterChecks(50, 1000L)));
    }

    @Test
    void reusableParser_andNoLeakedHandles() {
        int before = lynxindex.parsing.TreeSitter.liveHandles();
        try (TsParser p = TsParser.forGo()) {
            byte[] b = SAMPLE.getBytes(StandardCharsets.UTF_8);
            assertEquals(GoElementExtractor.extract(p, b), GoElementExtractor.extract(p, b));
        }
        assertEquals(before, lynxindex.parsing.TreeSitter.liveHandles());
    }

    @Test
    void versionConstantHasASingleSource_andRegistryHasAnExtractor() {
        assertEquals(GoElementExtractor.PARSER_VERSION, ParserRegistry.GO_PARSER_VERSION);
        assertEquals("go@" + GoElementExtractor.PARSER_VERSION, ParserRegistry.GO.name());
        assertTrue(ParserRegistry.hasExtractor(ParserRegistry.GO));
        assertEquals(ParserRegistry.GO, ParserRegistry.forPath("cmd/main.go", null));
    }

    @Test
    void extractorHasNoDatabaseDependency() throws IOException {
        String src = Files.readString(Path.of("src/lynxindex/parsing/GoElementExtractor.java"));
        assertFalse(src.contains("java.sql"));
        assertFalse(src.matches("(?s).*import\\s+lynxindex\\.(?!parsing\\.)[A-Za-z].*"));
    }

    // ===== real Go tree =====

    /**
     * Real Go tree: a directory of real sources given by the environment variable {@code LYNX_REAL_TREE_DIR} (crush, fantasy, zot
     * and others; read only). Every .go file up to the default element size limit must extract without a failure and
     * without a duplicate natural key.
     */
    @Test
    void realGoTree_everyFileExtracts_keysAreUnique() throws Exception {
        String dir = System.getenv("LYNX_REAL_TREE_DIR");
        assumeTrue(dir != null && !dir.isBlank(), "skipped: set LYNX_REAL_TREE_DIR to a directory of real Go sources to run this test");
        Path root = Path.of(dir);
        assumeTrue(Files.isDirectory(root), "skipped: LYNX_REAL_TREE_DIR is not a directory: " + root);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> p.toString().endsWith(".go") && Files.isRegularFile(p)
                    && !Files.isSymbolicLink(p)).sorted().toList();
        }
        assumeTrue(files.size() > 100, "expected a large Go tree under " + root + ", found " + files.size());
        AtomicInteger totalA = new AtomicInteger();
        AtomicInteger skippedLargeA = new AtomicInteger();
        long t0 = System.nanoTime();
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        RealTreeParallel.forEachFile(files, TsParser::forGo, (parser, f) -> {
            if (Files.size(f) > 512 * 1024) {
                skippedLargeA.incrementAndGet();
                return;
            }
            try {
                List<Element> es = GoElementExtractor.extract(parser, Files.readAllBytes(f));
                assertUnique(es);
                for (int i = 0; i < es.size(); i++) {
                    Element e = es.get(i);
                    assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                    assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                    if (e.docStartLine() != null) {
                        assertTrue(e.docEndLine() < e.startLine(), f + " " + row(e));
                    }
                }
                totalA.addAndGet(es.size());
            } catch (AssertionError | RuntimeException ex) {
                failures.add(f + ": " + ex.getMessage());
            }
        });
        int total = totalA.get();
        int skippedLarge = skippedLargeA.get();
        System.out.println("GoElementExtractorTest real tree " + root + ": files=" + files.size() + " skippedLarge="
                + skippedLarge + " elements=" + total + " failures=" + failures.size() + " ms="
                + (System.nanoTime() - t0) / 1_000_000);
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(total > 1000, "elements: " + total);
    }
}
