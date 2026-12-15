// @file_purpose Tests for CElementExtractor: sample elements, doc comments, start lines, unusual C constructs, ERROR tolerance, uniqueness over a real C tree.
// @keywords CElementExtractorTest realCTree linux-headers SYSCALL_DEFINE3 knrDefinition typedefStruct anonymousUnionAndStruct bitfields functionPointers ifdefBranches
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lynxindex.parsing.CElementExtractor;
import lynxindex.parsing.Element;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Tag("slow")
class CElementExtractorTest {
    private static final String SAMPLE = """
            #include <stdio.h>

            /**
             * Per-cpu runqueue.
             */
            struct rq {
                int cpu;
                struct task *curr, *idle;
            };

            enum color {
                RED,
                GREEN = 2
            };

            /* Initialise the scheduler. */
            void sched_init(struct rq *rq, int cpu)
            {
                rq->cpu = cpu;
            }

            static int plain(void) { return 0; }
            """;

    private static List<Element> extract(String src) {
        return CElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(CElementExtractorTest::row).toList();
    }

    private static Element byName(List<Element> es, String qname) {
        return es.stream().filter(e -> e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError(qname + " not in " + rows(es)));
    }

    @Test
    void sample_yieldsExactlyTheExpectedList() {
        List<String> expected = List.of(
                "st|rq|null|6-9|null",
                "fld|rq.cpu|null|7-7|0",
                "fld|rq.curr|null|8-8|0",
                "fld|rq.idle|null|8-8|0",
                "enm|color|null|11-14|null",
                "ev|color.RED|null|12-12|4",
                "ev|color.GREEN|null|13-13|4",
                "fn|sched_init(struct rq *, int)|void|17-20|null",
                "fn|plain(void)|int|22-22|null");
        assertEquals(expected, rows(extract(SAMPLE)));
    }

    @Test
    void sample_docComments() {
        List<Element> es = extract(SAMPLE);
        Element st = byName(es, "rq");
        assertEquals("Per-cpu runqueue.", st.docText());
        assertEquals(3, st.docStartLine());
        assertEquals(5, st.docEndLine());
        Element fn = byName(es, "sched_init(struct rq *, int)");
        assertEquals("Initialise the scheduler.", fn.docText());
        assertEquals(16, fn.docStartLine());
        assertEquals(16, fn.docEndLine());
        assertNull(byName(es, "plain(void)").docText());
        assertNull(byName(es, "plain(void)").docStartLine());
        assertNull(byName(es, "color").docText());
    }

    @Test
    void sample_returnTypeSetOnlyForFunctions() {
        for (Element e : extract(SAMPLE)) {
            assertEquals(e.kind().equals("fn"), e.returnType() != null, e.qualifiedName());
        }
    }

    @Test
    void sample_noDuplicateKeys() {
        assertUnique(extract(SAMPLE));
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + row(e));
        }
    }

    // ===== doc comment attachment =====

    @Test
    void doc_plainBlockMustBeAdjacent_blankLineBreaksIt_slashSlashNeverCounts() {
        List<Element> es = extract("""
                /* adjacent */
                int a(void) { return 0; }

                /* separated */

                int b(void) { return 0; }

                // line comment
                int c(void) { return 0; }

                /** javadoc style, blank line is fine */

                int d(void) { return 0; }
                """);
        assertEquals("adjacent", byName(es, "a(void)").docText());
        assertNull(byName(es, "b(void)").docText());
        assertNull(byName(es, "c(void)").docText());
        assertEquals("javadoc style, blank line is fine", byName(es, "d(void)").docText());
    }

    @Test
    void doc_trailingCommentOfPreviousDeclarationIsNotAttached() {
        List<Element> es = extract("""
                struct s {
                    int a; /* about a */
                    int b;
                    int c; /**< about c */
                    /* about d */
                    int d;
                };
                int x; /* trailing */
                int f(void) { return 0; }
                """);
        assertNull(byName(es, "s.b").docText());
        assertNull(byName(es, "f(void)").docText());
        assertEquals("about d", byName(es, "s.d").docText());
        assertNull(byName(es, "s.c").docText());
    }

    @Test
    void doc_markersAndLeadingStarsAreStripped() {
        List<Element> es = extract("""
                /**
                 * First line.
                 *   Indented.
                 */
                void f(void) { }
                """);
        assertEquals("First line.\n  Indented.", es.get(0).docText());
    }

    @Test
    void doc_survivesAnIfdefBetweenCommentAndDeclaration() {
        List<Element> es = extract("""
                /** Documented. */
                #ifdef CONFIG_X
                int f(void) { return 1; }
                #endif
                """);
        assertEquals("Documented.", es.get(0).docText());
    }

    @Test
    void doc_defineBetweenCommentAndDeclarationBreaksAttachment() {
        List<Element> es = extract("""
                /* about the macro */
                #define X 1
                int f(void) { return X; }
                """);
        assertNull(es.get(0).docText());
    }

    @Test
    void doc_onEnumerators() {
        List<Element> es = extract("""
                enum e {
                    /** first */
                    A,
                    B, /* trailing b */
                    C
                };
                """);
        assertEquals("first", byName(es, "e.A").docText());
        assertNull(byName(es, "e.B").docText());
        assertNull(byName(es, "e.C").docText());
    }

    // ===== start line: storage class, inline, attributes =====

    @Test
    void startLine_includesStaticInlineAndAttributeMacros_docEndsBefore() {
        List<Element> es = extract("""
                /** Doc. */
                static inline __attribute__((always_inline))
                int
                fast(int x)
                {
                    return x;
                }

                static int __init slow(void) { return 0; }
                """);
        Element fast = byName(es, "fast(int)");
        assertEquals(2, fast.startLine());
        assertEquals(7, fast.endLine());
        assertEquals(1, fast.docEndLine());
        assertEquals("int", fast.returnType());
        Element slow = byName(es, "slow(void)");
        assertEquals(9, slow.startLine());
        assertEquals("int", slow.returnType());
    }

    @Test
    void staticInlineInHeader_isAFunctionWithItsReturnTypeOnly() {
        List<Element> es = extract("""
                static inline struct rq *rq_of(const struct task *t, unsigned long flags)
                {
                    return t->rq;
                }
                """);
        assertEquals(List.of("fn|rq_of(const struct task *, unsigned long)|struct rq *|1-4|null"), rows(es));
    }

    // ===== unusual cases =====

    @Test
    void functionPointers_asParametersAndAsReturnType() {
        List<Element> es = extract("""
                int reg(int (*cb)(int, char *), void *data) { return 0; }
                void (*signal_h(int sig, void (*handler)(int)))(int)
                {
                    return 0;
                }
                """);
        assertEquals(List.of(
                "fn|reg(int (*)(int, char *), void *)|int|1-1|null",
                "fn|signal_h(int, void (*)(int))|void (*)(int)|2-5|null"), rows(es));
    }

    @Test
    void functionPointerStructMember_isAField() {
        List<Element> es = extract("struct ops {\n    void (*notify)(struct ops *, int);\n    int (*const table[4])(void);\n};\n");
        assertEquals(List.of("st|ops|null|1-4|null", "fld|ops.notify|null|2-2|0", "fld|ops.table|null|3-3|0"), rows(es));
    }

    @Test
    void knrDefinition_typesComeFromTheDeclarationList() {
        List<Element> es = extract("""
                int kr(a, b, c)
                int a;
                char *b;
                {
                    return 0;
                }
                """);
        assertEquals(List.of("fn|kr(int, char *, int)|int|1-6|null"), rows(es));
    }

    @Test
    void prototypesAndVariablesAreNotElements() {
        assertEquals(List.of(), extract("""
                int proto(int);
                extern struct rq runqueues;
                static int counter = 3;
                struct rq *global;
                typedef int myint;
                #define MAX 4
                """));
    }

    @Test
    void macroWrappedDefinitions_areInvisible_butDoNotFailTheFile() {
        List<Element> es = extract("""
                SYSCALL_DEFINE3(read, unsigned int, fd, char __user *, buf)
                {
                    return 1;
                }

                DEFINE_PER_CPU(struct rq, runqueues);

                int after(void) { return 0; }
                """);
        assertEquals(List.of("fn|after(void)|int|8-8|null"), rows(es));
    }

    @Test
    void anonymousUnionAndStruct_membersAreFlattenedIntoTheEnclosingStruct() {
        List<Element> es = extract("""
                struct pkt {
                    int kind;
                    union {
                        int i;
                        float f;
                    };
                    struct {
                        int x, y;
                    } pos;
                };
                """);
        assertEquals(List.of(
                "st|pkt|null|1-10|null",
                "fld|pkt.kind|null|2-2|0",
                "fld|pkt.i|null|4-4|0",
                "fld|pkt.f|null|5-5|0",
                "fld|pkt.pos|null|7-9|0",
                "fld|pkt.pos.x|null|8-8|4",
                "fld|pkt.pos.y|null|8-8|4"), rows(es));
    }

    @Test
    void nestedNamedStruct_isItsOwnElementNamedByTagWithTheOuterAsParent() {
        List<Element> es = extract("""
                struct outer {
                    struct inner {
                        int q;
                    } in;
                    int z;
                };
                """);
        assertEquals(List.of(
                "st|outer|null|1-6|null",
                "st|inner|null|2-4|0",
                "fld|inner.q|null|3-3|1",
                "fld|outer.in|null|2-4|0",
                "fld|outer.z|null|5-5|0"), rows(es));
    }

    @Test
    void bitfields_namedAreFields_unnamedPaddingIsSkipped() {
        List<Element> es = extract("struct bits {\n    unsigned a : 3;\n    unsigned : 2;\n    unsigned b : 1, c : 4;\n};\n");
        assertEquals(List.of("st|bits|null|1-5|null", "fld|bits.a|null|2-2|0", "fld|bits.b|null|4-4|0",
                "fld|bits.c|null|4-4|0"), rows(es));
    }

    @Test
    void typedefStruct_isNamedByTagWhenPresent_byTypedefNameWhenAnonymous() {
        List<Element> es = extract("""
                typedef struct { int a; } Plain;
                typedef struct node { struct node *next; } Node;
                typedef enum { OFF, ON } Switch;
                typedef union { int i; float f; } Num;
                typedef struct fwd fwd_t;
                """);
        assertEquals(List.of(
                "st|Plain|null|1-1|null",
                "fld|Plain.a|null|1-1|0",
                "st|node|null|2-2|null",
                "fld|node.next|null|2-2|2",
                "enm|Switch|null|3-3|null",
                "ev|Switch.OFF|null|3-3|4",
                "ev|Switch.ON|null|3-3|4",
                "st|Num|null|4-4|null",
                "fld|Num.i|null|4-4|7",
                "fld|Num.f|null|4-4|7"), rows(es));
    }

    @Test
    void anonymousEnum_valuesAreRootElementsNamedByTheirOwnName() {
        List<Element> es = extract("enum { A, B = 5 };\n");
        assertEquals(List.of("ev|A|null|1-1|null", "ev|B|null|1-1|null"), rows(es));
    }

    @Test
    void structDefinedInADeclarationWithVariables_staysOneStruct_staticKeepsStartLine() {
        List<Element> es = extract("static struct cfg {\n    int v;\n} defaults = { 1 }, other;\n");
        assertEquals(List.of("st|cfg|null|1-3|null", "fld|cfg.v|null|2-2|0"), rows(es));
    }

    @Test
    void unionIsAStructKind() {
        assertEquals(List.of("st|u|null|1-1|null", "fld|u.a|null|1-1|0"), rows(extract("union u { int a; };\n")));
    }

    @Test
    void ifdefBranches_bothIndexed_extraBlocksAreTransparent() {
        List<Element> es = extract("""
                #ifdef CONFIG_SMP
                int pick(int cpu) { return cpu; }
                #else
                int pick(int cpu) { return 0; }
                #endif
                #ifdef __cplusplus
                extern "C" {
                #endif
                int ext(void) { return 0; }
                #ifdef __cplusplus
                }
                #endif
                """);
        assertEquals(List.of("fn|pick(int)|int|2-2|null", "fn|pick(int)|int|4-4|null", "fn|ext(void)|int|9-9|null"),
                rows(es));
    }

    @Test
    void duplicateKey_failsTheFile() {
        CElementExtractor.ExtractionException ex = assertThrows(CElementExtractor.ExtractionException.class,
                () -> extract("int f(void) { return 0; } int f(void) { return 1; }\n"));
        assertTrue(ex.getMessage().contains("f(void)"), ex.getMessage());
    }

    // ===== errors, empty files, utf-8, reuse =====

    @Test
    void syntaxError_keepsElementsOutsideIt() {
        List<Element> es = extract("""
                int first(void) { return 0; }
                struct s { int a; };
                int broken(void) { int = ; ]] }
                int last(void) { return 0; }
                """);
        List<String> names = es.stream().map(Element::qualifiedName).toList();
        assertTrue(names.contains("first(void)"), names.toString());
        assertTrue(names.contains("s"), names.toString());
        assertTrue(names.contains("broken(void)"), names.toString());
        assertTrue(names.contains("last(void)"), names.toString());
    }

    @Test
    void syntaxErrorInAParameterList_swallowsWhatFollowsButNotWhatPrecedes() {
        List<Element> es = extract("int first(void) { return 0; }\nint broken( { int = ; ]] }\nint last(void) { return 0; }\n");
        List<String> names = es.stream().map(Element::qualifiedName).toList();
        assertTrue(names.contains("first(void)"), names.toString());
    }

    @Test
    void unbalancedPreprocessorMakingTheWholeTreeAnError_stillYieldsTheDeclarations() {
        List<Element> es = extract("#ifndef H\n#define H\nstruct a { int x; };\nint f(void) { return 0; }\n#if 1\n");
        assertTrue(es.stream().anyMatch(e -> e.qualifiedName().equals("a")), rows(es).toString());
    }

    @Test
    void macroOnlyContentWithErrors_isAnEmptyListNotAFailure() {
        assertEquals(List.of(), extract("#define X 1\nFOO(;;) @@ )\n#ifdef A\nBAR(a b c ;\n#endif\n"));
    }

    @Test
    void macroWrappedMembers_canLoseTheEnclosingStructAndWhatFollows_butDoNotFailTheFile() {
        // verbatim shape from the kernel's cvmx-l2c.h: the grammar reads the nested macro calls as one syntax error
        // that swallows the header of "union cvmx_l2c_tag" and the rest of the file; nothing is extracted (known limit),
        // but the file does not fail
        List<Element> es = extract("""
                union cvmx_l2c_tag {
                    uint64_t u64;
                    struct {
                        __BITFIELD_FIELD(uint64_t reserved:28,
                        __BITFIELD_FIELD(uint64_t V:1,
                        __BITFIELD_FIELD(uint64_t D:1,
                        __BITFIELD_FIELD(uint64_t L:1,
                        __BITFIELD_FIELD(uint64_t U:1,
                        __BITFIELD_FIELD(uint64_t addr:32,
                        ;))))))
                    } s;
                };

                enum e { A };
                """);
        assertEquals(List.of(), rows(es));
    }

    @Test
    void macroCallAsAMember_isNotAField() {
        List<Element> es = extract("struct m {\n    int a;\n    DECLARE_THING(int b);\n    int c;\n};\n");
        assertEquals(List.of("st|m|null|1-5|null", "fld|m.a|null|2-2|0", "fld|m.c|null|4-4|0"), rows(es));
    }

    @Test
    void multiDeclaratorAnonymousStruct_listsItsMembersOnce() {
        List<Element> es = extract("""
                struct t {
                    struct {
                        struct tagged { int q; } inner;
                    } a, b;
                };
                """);
        assertEquals(List.of(
                "st|t|null|1-5|null",
                "fld|t.a|null|2-4|0",
                "st|tagged|null|3-3|1",
                "fld|tagged.q|null|3-3|2",
                "fld|t.a.inner|null|3-3|1",
                "fld|t.b|null|2-4|0"), rows(es));
    }

    @Test
    void unparsableFile_throws() {
        assertThrows(CElementExtractor.ExtractionException.class,
                () -> extract("@@@ ### this is not c at all ((("));
    }

    @Test
    void emptyIncludeOnlyAndCommentOnlyFiles_yieldNothing() {
        assertEquals(List.of(), extract(""));
        assertEquals(List.of(), extract("#include <stdio.h>\n"));
        assertEquals(List.of(), extract("/* only a comment */\n"));
    }

    @Test
    void utf8Content_linesStayCorrect() {
        List<Element> es = extract("/* äöü € */\nconst char *s = \"äöü\";\nint m(void) { return 0; }\n");
        assertEquals(3, es.get(0).startLine());
    }

    @Test
    void reusableParser_andNoLeakedHandles() {
        int before = lynxindex.parsing.TreeSitter.liveHandles();
        try (TsParser p = TsParser.forC()) {
            byte[] b = SAMPLE.getBytes(StandardCharsets.UTF_8);
            assertEquals(CElementExtractor.extract(p, b), CElementExtractor.extract(p, b));
        }
        assertEquals(before, lynxindex.parsing.TreeSitter.liveHandles());
    }

    @Test
    void versionConstantHasASingleSource_andRegistryHasAnExtractor() {
        assertEquals(CElementExtractor.PARSER_VERSION, ParserRegistry.C_PARSER_VERSION);
        assertEquals("c@" + CElementExtractor.PARSER_VERSION, ParserRegistry.C.name());
        assertTrue(ParserRegistry.hasExtractor(ParserRegistry.C));
        assertEquals(ParserRegistry.C, ParserRegistry.forPath("include/linux/sched.h", null));
    }

    @Test
    void extractorHasNoDatabaseDependency() throws IOException {
        String src = Files.readString(Path.of("src/lynxindex/parsing/CElementExtractor.java"));
        assertFalse(src.contains("java.sql"));
        assertFalse(src.matches("(?s).*import\\s+lynxindex\\.(?!parsing\\.)[A-Za-z].*"));
    }

    // ===== real C tree =====

    /**
     * Real C tree: the installed Linux kernel headers (/usr/src/linux-headers-* or linux-hwe-*-headers-*), else
     * /usr/include. Every .c/.h file must extract without a failure and without a duplicate key.
     */
    @Test
    void realCTree_everyFileExtracts_keysAreUnique() throws Exception {
        Path root = realCTree();
        assumeTrue(root != null, "no real C tree found (no /usr/src/linux*headers* and no /usr/include)");
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> (p.toString().endsWith(".h") || p.toString().endsWith(".c"))
                    && Files.isRegularFile(p) && !Files.isSymbolicLink(p)).sorted().toList();
        }
        assertTrue(files.size() > 100, "expected a large tree under " + root + ", found " + files.size());
        AtomicInteger totalA = new AtomicInteger();
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        RealTreeParallel.forEachFile(files, TsParser::forC, (parser, f) -> {
            try {
                List<Element> es = CElementExtractor.extract(parser, Files.readAllBytes(f));
                assertUnique(es);
                for (int i = 0; i < es.size(); i++) {
                    Element e = es.get(i);
                    assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                    assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                    if (e.docStartLine() != null && !e.kind().equals("fld")) {
                        assertTrue(e.docEndLine() <= e.startLine(), f + " " + row(e));
                    }
                }
                totalA.addAndGet(es.size());
            } catch (AssertionError | RuntimeException ex) {
                failures.add(f + ": " + ex.getMessage());
            }
        });
        int total = totalA.get();
        System.out.println("CElementExtractorTest real tree " + root + ": files=" + files.size() + " elements=" + total
                + " failures=" + failures.size());
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(total > 1000, "elements: " + total);
    }

    static Path realCTree() throws IOException {
        Path usrSrc = Path.of("/usr/src");
        if (Files.isDirectory(usrSrc)) {
            try (Stream<Path> s = Files.list(usrSrc)) {
                List<Path> cands = s.filter(p -> p.getFileName().toString().matches("linux.*headers.*")
                        && Files.isDirectory(p.resolve("include"))).sorted().toList();
                if (!cands.isEmpty()) {
                    return cands.get(cands.size() - 1).resolve("include");
                }
            }
        }
        Path inc = Path.of("/usr/include");
        return Files.isDirectory(inc) ? inc : null;
    }

    /**
     * Ticket 2454: namedChildren() must be linear. Consecutive comments (tree-sitter extras) at the top level are the
     * slow path of ts_node_named_child: 40,000 of them took about 12 s before the fix.
     */
    @Test
    void flatFileOf40000CommentNodesExtractsFast() {
        StringBuilder sb = new StringBuilder(700_000);
        for (int i = 0; i < 40_000; i++) {
            sb.append("/* c").append(i).append(" */\n");
        }
        sb.append("int last(int a) { return a; }\n");
        byte[] src = sb.toString().getBytes(StandardCharsets.UTF_8);
        long[] ms = new long[1];
        List<Element> els = assertTimeoutPreemptively(java.time.Duration.ofSeconds(120), () -> {
            long t0 = System.nanoTime();
            List<Element> r = CElementExtractor.extract(src);
            ms[0] = (System.nanoTime() - t0) / 1_000_000;
            return r;
        });
        System.out.println("2454 extraction of 40000 top-level comments: " + ms[0] + " ms");
        assertEquals(1, els.size());
        assertTrue(ms[0] < 2000, "extraction took " + ms[0] + " ms");
    }

    /** Ticket 2454: a flat file of 40,000 documented function definitions stays fast. */
    @Test
    void flatFileOf40000DocumentedFunctionsExtractsFast() {
        StringBuilder sb = new StringBuilder(1_500_000);
        for (int i = 0; i < 40_000; i++) {
            sb.append("/** doc ").append(i).append(" */\nint f").append(i).append("(int a) { return a; }\n");
        }
        byte[] src = sb.toString().getBytes(StandardCharsets.UTF_8);
        long t0 = System.nanoTime();
        List<Element> els = CElementExtractor.extract(src);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.println("2454 extraction of 40000 documented functions: " + ms + " ms");
        assertEquals(40_000, els.size());
        assertTrue(ms < 10_000, "extraction took " + ms + " ms");
    }
}
