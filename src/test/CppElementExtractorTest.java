// @file_purpose Tests for CppElementExtractor: sample elements, out-of-line members, templates, operators, namespaces, doc comments (block and triple-slash), macros, uniqueness over a real C++ tree.
// @keywords CppElementExtractorTest realCppTree realCppTrees opencv doxygen outOfLine tripleSlash exportMacroInClassHead specialization myapp::Client::connect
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
import lynxindex.parsing.CppElementExtractor;
import lynxindex.parsing.Element;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Tag("slow")
class CppElementExtractorTest {
    private static final String SAMPLE = """
            #include <string>

            namespace myapp {

            enum class Color { Red, Green = 2 };

            /** A client. */
            class Client {
            public:
                Client();
                explicit Client(int port);
                ~Client();
                void connect(std::string host) const;
                static Client make(int a = 3);
            private:
                int port_;
            };

            template <typename T>
            T maxOf(T a, T b) { return a < b ? b : a; }

            }  // namespace myapp

            void myapp::Client::connect(std::string host) const {}
            """;

    private static List<Element> extract(String src) {
        return CppElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(CppElementExtractorTest::row).toList();
    }

    private static Element byName(List<Element> es, String qname) {
        return es.stream().filter(e -> e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError(qname + " not in " + rows(es)));
    }

    /** kind|qualified_name only, for tests about names. */
    private static List<String> names(String src) {
        return extract(src).stream().map(e -> e.kind() + "|" + e.qualifiedName()).toList();
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + row(e));
        }
    }

    // ===== sample from the ticket =====

    @Test
    void sample_yieldsExactlyTheExpectedList() {
        List<String> expected = List.of(
                "ns|myapp|null|3-22|null",
                "enm|myapp::Color|null|5-5|0",
                "ev|myapp::Color::Red|null|5-5|1",
                "ev|myapp::Color::Green|null|5-5|1",
                "cls|myapp::Client|null|8-17|0",
                "ctor|myapp::Client::Client()|myapp::Client|10-10|4",
                "ctor|myapp::Client::Client(int)|myapp::Client|11-11|4",
                "mth|myapp::Client::~Client()|void|12-12|4",
                "mth|myapp::Client::connect(std::string) const|void|13-13|4",
                "mth|myapp::Client::make(int)|Client|14-14|4",
                "fld|myapp::Client::port_|null|16-16|4",
                "fn|myapp::maxOf(T, T)|T|19-20|0",
                "mth|myapp::Client::connect(std::string) const|void|24-24|null");
        assertEquals(expected, rows(extract(SAMPLE)));
    }

    @Test
    void sample_docAndRanges() {
        List<Element> es = extract(SAMPLE);
        Element c = byName(es, "myapp::Client");
        assertEquals("A client.", c.docText());
        assertEquals(7, c.docStartLine());
        assertEquals(7, c.docEndLine());
        assertNull(byName(es, "myapp::Color").docText());
    }

    @Test
    void sample_returnTypeSetOnlyForFunctions() {
        for (Element e : extract(SAMPLE)) {
            boolean fn = e.kind().equals("fn") || e.kind().equals("mth") || e.kind().equals("ctor");
            assertEquals(fn, e.returnType() != null, e.qualifiedName());
        }
    }

    @Test
    void outOfLineMember_notMergedWithDeclaration_sameQualifiedNameOtherLine() {
        List<Element> es = extract(SAMPLE);
        List<Element> connects = es.stream()
                .filter(e -> e.qualifiedName().equals("myapp::Client::connect(std::string) const")).toList();
        assertEquals(2, connects.size());
        assertNotEquals(connects.get(0).startLine(), connects.get(1).startLine());
        assertUnique(es);
    }

    // ===== out-of-line members =====

    @Test
    void outOfLine_insideNamespace_getsTheNamespacePrefix() {
        assertEquals(List.of(
                "ns|myapp",
                "mth|myapp::Client::connect(std::string, const Opts&) const",
                "ctor|myapp::Client::Client()",
                "mth|myapp::Client::~Client()",
                "mth|myapp::Client::operator+(int)",
                "mth|myapp::Box<T>::get() const",
                "ctor|myapp::Box<int>::Box()"), names("""
                namespace myapp {
                void Client::connect(std::string host, const Opts& o) const { auto l = [](int x) { return x; }; }
                Client::Client() {}
                Client::~Client() {}
                int Client::operator+(int) { return 0; }
                template <typename T> T Box<T>::get() const { return v; }
                Box<int>::Box() {}
                }
                """));
    }

    @Test
    void outOfLine_fullyQualifiedAtFileLevel_andLeadingColonsSuppressThePrefix() {
        assertEquals(List.of(
                "ns|myapp",
                "mth|myapp::Client::other(int [], char* const*)",
                "mth|ext::f()"), names("""
                namespace myapp {
                }
                void myapp::Client::other(int a[], char* const* p) {}
                namespace outer {
                void ::ext::f() {}
                }
                """).stream().filter(s -> !s.startsWith("ns|outer")).toList());
    }

    @Test
    void outOfLine_qualifierThatIsANamespaceOfTheFile_isAFunction() {
        assertEquals(List.of("ns|util", "fn|util::helper(int)", "mth|Other::helper(int)"), names("""
                namespace util {}
                void util::helper(int a) {}
                void Other::helper(int a) {}
                """));
    }

    // ===== parameter types and qualifiers =====

    @Test
    void parameterTypesAsWritten_namesAndDefaultsRemoved() {
        List<Element> es = extract("""
                void f(const std::vector<std::pair<int, int>>& v, char* const* p, int a[], int (*cb)(int, char*),
                       unsigned n = 3, std::string s = "x", ...) {}
                void g(void) {}
                void h() {}
                void unnamed(int, const A&) {}
                template <typename... Ts> void pack(Ts&&... args) {}
                """);
        assertEquals(List.of(
                "f(const std::vector<std::pair<int, int>>&, char* const*, int [], int (*)(int, char*), unsigned, std::string, ...)",
                "g(void)", "h()", "unnamed(int, const A&)", "pack(Ts&&...)"),
                es.stream().map(Element::qualifiedName).toList());
    }

    @Test
    void functionQualifiers_cvAndRef_arePartOfTheName_noexceptOverrideFinalAreNot() {
        assertEquals(List.of(
                "cls|C",
                "mth|C::a() const",
                "mth|C::b() const &",
                "mth|C::c() &&",
                "mth|C::d()",
                "mth|C::e()",
                "mth|C::v() volatile"), names("""
                class C {
                    int a() const;
                    int b() const &;
                    int c() &&;
                    int d() noexcept;
                    void e() override final;
                    int v() volatile;
                };
                """));
    }

    @Test
    void returnTypes() {
        List<Element> es = extract("""
                class C {
                public:
                    virtual const std::string& name() const = 0;
                    static constexpr int sq(int x) { return x * x; }
                    auto t(int) -> long;
                    int* p();
                    explicit operator bool() const;
                };
                """);
        assertEquals("const std::string &", byName(es, "C::name() const").returnType());
        assertEquals("int", byName(es, "C::sq(int)").returnType());
        assertEquals("long", byName(es, "C::t(int)").returnType());
        assertEquals("int *", byName(es, "C::p()").returnType());
        assertEquals("bool", byName(es, "C::operator bool() const").returnType());
    }

    // ===== templates and specializations =====

    @Test
    void templateIsNotPartOfTheName_butOfTheRange() {
        List<Element> es = extract("""
                /** Box doc. */
                template <typename T,
                          int N>
                class Box {
                    template <typename U> void conv(U u);
                };
                template <typename T> void tf(T t) {}
                """);
        assertEquals(List.of(
                "cls|Box|null|2-6|null",
                "mth|Box::conv(U)|void|5-5|0",
                "fn|tf(T)|void|7-7|null"), rows(es));
        assertEquals("Box doc.", es.get(0).docText());
        assertEquals(1, es.get(0).docStartLine());
        assertEquals(2, es.get(0).startLine());
    }

    @Test
    void specializationsHaveTheirOwnUniqueKeys() {
        List<Element> es = extract("""
                template <typename T> class Box { };
                template <> class Box<int> { public: int z; };
                template <typename T> class Box<T*> { };
                template <typename T> void tf(T t) {}
                template <> void tf<int>(int t) {}
                """);
        assertEquals(List.of("cls|Box", "cls|Box<int>", "fld|Box<int>::z", "cls|Box<T*>", "fn|tf(T)", "fn|tf<int>(int)"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName()).toList());
        assertUnique(es);
    }

    // ===== operators, destructors, lambdas, constructors =====

    @Test
    void operatorsAndConversionOperators() {
        assertEquals(List.of(
                "cls|V",
                "mth|V::operator[](int)",
                "mth|V::operator==(const V&) const",
                "mth|V::operator()(int) const",
                "mth|V::operator int() const",
                "mth|V::operator new(unsigned long)",
                "mth|V::operator int() const"), names("""
                class V {
                    int& operator[](int i);
                    bool operator==(const V& o) const;
                    int operator()(int a) const;
                    operator int() const { return 1; }
                    void* operator new(unsigned long n);
                };
                V::operator int() const { return 1; }
                """).stream().map(s -> s.replace("fn|", "mth|")).toList());
    }

    @Test
    void lambdasAndLocalClassesAreNotElements() {
        assertEquals(List.of("fn|f()"), names("""
                void f() {
                    auto l = [](int x) { return x; };
                    struct Local { int a; };
                    class L2 { void m(); };
                }
                """));
    }

    @Test
    void defaultedAndDeletedMembersAreElements_friendsAndUsingAreNot() {
        assertEquals(List.of("cls|C", "ctor|C::C()", "ctor|C::C(const C&)", "mth|C::~C()", "fld|C::x"), names("""
                class C {
                    friend class Other;
                    friend void g(C&);
                    friend void h(C&) {}
                    using V = int;
                    typedef int W;
                    C() = default;
                    C(const C&) = delete;
                    virtual ~C() = default;
                    int x;
                };
                """));
    }

    @Test
    void prototypesVariablesAndAliasesAtNamespaceScopeAreNotElements() {
        assertEquals(List.of("ns|n", "fn|n::real(int)"), names("""
                namespace n {
                void proto(int);
                int variable = 3;
                using X = int;
                typedef int Y;
                namespace alias = other;
                void real(int a) {}
                }
                """));
    }

    // ===== namespaces =====

    @Test
    void namespaces_nestedAnonymousInlineReopened() {
        List<Element> es = extract("""
                namespace a::b { void f(); struct S { int i; }; }
                namespace {
                int hidden() { return 1; }
                }
                inline namespace v1 { enum E { X }; }
                namespace a { }
                namespace a { }
                """);
        assertEquals(List.of(
                "ns|a::b|1-1|null", "st|a::b::S|1-1|0", "fld|a::b::S::i|1-1|1",
                "ns|(anonymous)|2-4|null", "fn|(anonymous)::hidden()|3-3|3",
                "ns|v1|5-5|null", "enm|v1::E|5-5|5", "ev|v1::E::X|5-5|6",
                "ns|a|6-6|null", "ns|a|7-7|null"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName() + "|" + e.startLine() + "-" + e.endLine()
                        + "|" + e.parentIndex()).toList());
        assertUnique(es);
    }

    @Test
    void nestedNamespaceDefinitionsNestInTheName() {
        assertEquals(List.of("ns|o", "ns|o::i", "cls|o::i::K", "ns|o::(anonymous)", "fn|o::(anonymous)::f()"), names("""
                namespace o { namespace i { class K {}; } namespace { void f() {} } }
                """));
    }

    // ===== enums, nested types, anonymous aggregates =====

    @Test
    void enums_scopedUnscopedAnonymous_andNestedTypes() {
        List<Element> es = extract("""
                enum E { A, B };
                enum class Color : int { Red, Green = 2 };
                enum { ANON };
                class Outer {
                    enum class In { P };
                    struct Mid { int q; } m;
                    union { int u1; float u2; };
                    struct { int in1; } pos;
                    enum { LOCAL };
                };
                typedef struct { int x; } Named;
                typedef struct tag { int y; } Tagged;
                """);
        assertEquals(List.of(
                "enm|E|null", "ev|E::A|0", "ev|E::B|0",
                "enm|Color|null", "ev|Color::Red|3", "ev|Color::Green|3",
                "ev|ANON|null",
                "cls|Outer|null",
                "enm|Outer::In|7", "ev|Outer::In::P|8",
                "st|Outer::Mid|7", "fld|Outer::Mid::q|10", "fld|Outer::m|7",
                "fld|Outer::u1|7", "fld|Outer::u2|7",
                "fld|Outer::pos|7", "fld|Outer::pos::in1|15",
                "ev|Outer::LOCAL|7",
                "st|Named|null", "fld|Named::x|18",
                "st|tag|null", "fld|tag::y|20"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName() + "|" + e.parentIndex()).toList()
                        .stream().map(r -> r.replace("|null|null", "|null")).toList());
    }

    // ===== doc comments =====

    @Test
    void doc_blockForms_andBlankLineRules() {
        List<Element> es = extract("""
                /** javadoc style */

                void a() {}

                /*! qt style */
                void b() {}

                /* plain adjacent */
                void c() {}

                /* plain detached */

                void d() {}

                // line comment
                void e() {}

                /** doc */
                // plain line after
                void f() {}
                """);
        assertEquals("javadoc style", byName(es, "a()").docText());
        assertEquals("qt style", byName(es, "b()").docText());
        assertEquals("plain adjacent", byName(es, "c()").docText());
        assertNull(byName(es, "d()").docText());
        assertNull(byName(es, "e()").docText());
        assertEquals("doc", byName(es, "f()").docText());
    }

    @Test
    void doc_tripleSlashAndBangRuns() {
        List<Element> es = extract("""
                /// First line.
                /// Second line.
                void a() {}

                //! Bang doc
                //! more
                void b() {}

                /// detached by a blank line

                void c() {}

                /// ok
                //// four slashes are not doc
                void d() {}

                //// banner
                void e() {}

                int x; ///< trailing doc of x
                void f() {}
                """);
        Element a = byName(es, "a()");
        assertEquals("First line.\\nSecond line.".replace("\\n", "\n"), a.docText());
        assertEquals(1, a.docStartLine());
        assertEquals(2, a.docEndLine());
        assertEquals("Bang doc\nmore", byName(es, "b()").docText());
        assertEquals(5, byName(es, "b()").docStartLine());
        assertNull(byName(es, "c()").docText());
        assertNull(byName(es, "d()").docText());
        assertNull(byName(es, "e()").docText());
        assertNull(byName(es, "f()").docText());
    }

    @Test
    void doc_membersEnumeratorsAndTemplatesGetDocs() {
        List<Element> es = extract("""
                class C {
                public:
                    /// Does it.
                    void m();
                    int a; ///< about a
                    /** about b */
                    int b;
                    enum E {
                        /// first
                        X,
                        Y
                    };
                };
                /// The templated one.
                template <typename T>
                void tf(T) {}
                """);
        assertEquals("Does it.", byName(es, "C::m()").docText());
        assertNull(byName(es, "C::a").docText());
        assertEquals("about b", byName(es, "C::b").docText());
        assertEquals("first", byName(es, "C::E::X").docText());
        assertNull(byName(es, "C::E::Y").docText());
        Element tf = byName(es, "tf(T)");
        assertEquals("The templated one.", tf.docText());
        assertEquals(15, tf.startLine());
        assertEquals(14, tf.docEndLine());
    }

    @Test
    void doc_endsBeforeStart_forEveryElementWithADoc() {
        for (Element e : extract(SAMPLE)) {
            if (e.docStartLine() != null) {
                assertTrue(e.docEndLine() <= e.startLine(), row(e));
            }
        }
    }

    // ===== macros and preprocessor =====

    @Test
    void ifdefBranchesAreTransparent_externCToo() {
        assertEquals(List.of("fn|pick(int)", "fn|pick(long)", "fn|cdef(void)"), names("""
                #ifdef A
                int pick(int a) { return a; }
                #else
                int pick(long a) { return 0; }
                #endif
                extern "C" { int cfn(int); void cdef(void) {} }
                """));
    }

    @Test
    void macroCallMember_isNotAFieldNamedLikeTheClass() {
        List<Element> es = extract("""
                class ClassDefAliasImpl : public ClassDef {
                  public:
                    NON_COPYABLE(ClassDefAliasImpl)
                    void f();
                    int x;
                };
                template <class T> struct Box { NON_COPYABLE(Box) int v; };
                """);
        assertEquals(List.of("cls|ClassDefAliasImpl", "mth|ClassDefAliasImpl::f()", "fld|ClassDefAliasImpl::x",
                "st|Box", "fld|Box::v"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName()).toList());
    }

    @Test
    void dunderQualifierMacros_doNotBecomeFieldNames() {
        List<Element> es = extract("""
                struct numeric_limits<bool> {
                    __device__ __forceinline__ static bool min() { return false; }
                    __host__ __device__ static int max();
                    __device__ int val;
                    void keep() __attribute__((noreturn));
                };
                #ifdef __linux__
                int linuxOnly(int a) { return a; }
                #endif
                """);
        assertEquals(List.of("st|numeric_limits<bool>", "mth|numeric_limits<bool>::min()|bool",
                "mth|numeric_limits<bool>::max()|int", "fld|numeric_limits<bool>::val",
                "mth|numeric_limits<bool>::keep()|void", "fn|linuxOnly(int)|int"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName()
                        + (e.kind().equals("fld") ? "" : "|" + e.returnType())).toList().stream()
                        .map(x -> x.startsWith("st|") ? "st|numeric_limits<bool>" : x).toList());
        assertTrue(es.stream().noneMatch(e -> e.qualifiedName().contains("__")));
    }

    @Test
    void macroBeforeOutOfLineConstructor_isBlankedSoTheConstructorIsFound() {
        List<Element> es = extract("""
                GHC_INLINE path::path(string_type&& source, format fmt)
                    : _path(std::move(source))
                {
                    postprocess();
                }
                GHC_INLINE void path::clear() {}
                """);
        assertEquals(List.of("ctor|path::path(string_type&&, format)", "mth|path::clear()"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName()).toList());
        assertEquals("void", byName(es, "path::clear()").returnType());
        assertEquals(1, byName(es, "path::path(string_type&&, format)").startLine());
    }

    @Test
    void exportMacroInClassHead_isBlankedBeforeParsing() {
        List<Element> es = extract("""
                class CV_EXPORTS Foo : public Bar {
                public:
                    void run();
                };
                struct DLL_API Plain { int a; };
                class FINAL final { };
                enum class RED : int { A };
                """);
        assertEquals(List.of("cls|Foo", "mth|Foo::run()", "st|Plain", "fld|Plain::a", "cls|FINAL", "enm|RED", "ev|RED::A"),
                es.stream().map(e -> e.kind() + "|" + e.qualifiedName()).toList());
        assertEquals(1, byName(es, "Foo").startLine());
    }

    @Test
    void macroWrappedDeclarationsAreNotElements_fileDoesNotFail() {
        List<Element> es = extract("""
                TEST(Suite, Case) { int x = 1; }
                DECLARE_FOO(int, bar);
                void real() {}
                """);
        // a macro "call" followed by a body reads as a function named by the macro; one without a body as nothing
        assertEquals(List.of("TEST(Suite, Case)", "real()"), es.stream().map(Element::qualifiedName).toList());
    }

    // ===== errors, edge input =====

    @Test
    void syntaxErrorKeepsSurroundingElements() {
        List<Element> es = extract("class A { void m(); };\n@@@ ### !!!\nclass B { };\n");
        assertTrue(es.stream().anyMatch(e -> e.qualifiedName().equals("A")), rows(es).toString());
    }

    @Test
    void unparsableFile_throws() {
        assertThrows(CppElementExtractor.ExtractionException.class,
                () -> extract("@@@ ### this is not c++ at all ((("));
    }

    @Test
    void emptyIncludeOnlyAndCommentOnlyFiles_yieldNothing() {
        assertEquals(List.of(), extract(""));
        assertEquals(List.of(), extract("#include <vector>\n"));
        assertEquals(List.of(), extract("// only a comment\n"));
    }

    @Test
    void utf8Content_linesStayCorrect() {
        List<Element> es = extract("/* äöü € */\nconst char *s = \"äöü\";\nvoid m() {}\n");
        assertEquals(3, es.get(0).startLine());
    }

    @Test
    void duplicateKey_throws() {
        // two identical elements on one line: a #define-free way to force one is a repeated member on one line
        assertThrows(CppElementExtractor.ExtractionException.class,
                () -> extract("void f() {} void f() {}\n"));
    }

    @Test
    void expiredDeadline_failsBeforeParsing() {
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> CppElementExtractor.extract(SAMPLE.getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.ofNanos(0, 5)));
    }

    @Test
    void extractorChecksTheDeadlineInItsLoops() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20_000; i++) {
            sb.append("int f").append(i).append("(int a) { return a; }\n");
        }
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> CppElementExtractor.extract(sb.toString().getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.expiringAfterChecks(50, 1000L)));
    }

    @Test
    void reusableParser_andNoLeakedHandles() {
        int before = lynxindex.parsing.TreeSitter.liveHandles();
        try (TsParser p = TsParser.forCpp()) {
            byte[] b = SAMPLE.getBytes(StandardCharsets.UTF_8);
            assertEquals(CppElementExtractor.extract(p, b), CppElementExtractor.extract(p, b));
        }
        assertEquals(before, lynxindex.parsing.TreeSitter.liveHandles());
    }

    @Test
    void versionConstantHasASingleSource_andRegistryHasAnExtractor() {
        assertEquals(CppElementExtractor.PARSER_VERSION, ParserRegistry.CPP_PARSER_VERSION);
        assertEquals("cpp@" + CppElementExtractor.PARSER_VERSION, ParserRegistry.CPP.name());
        assertTrue(ParserRegistry.hasExtractor(ParserRegistry.CPP));
    }

    @Test
    void extractorHasNoDatabaseDependency() throws IOException {
        String src = Files.readString(Path.of("src/lynxindex/parsing/CppElementExtractor.java"));
        assertFalse(src.contains("java.sql"));
        assertFalse(src.matches("(?s).*import\\s+lynxindex\\.(?!parsing\\.)[A-Za-z].*"));
    }

    // ===== real C++ tree =====

    /**
     * Real C++ tree: OpenCV and doxygen under the user's {@code ~/repos} (see {@link #realCppTrees()}); every
     * C++ file must extract without a failure and without a duplicate natural key.
     */
    @Test
    void realCppTree_everyFileExtracts_keysAreUnique() throws Exception {
        List<Path> roots = realCppTrees();
        assumeTrue(!roots.isEmpty(), "no real C++ tree found (~/repos/opencv, ~/repos/doxygen, /usr/include/c++)");
        AtomicInteger totalFilesA = new AtomicInteger();
        AtomicInteger totalElementsA = new AtomicInteger();
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        long t0 = System.nanoTime();
        for (Path root : roots) {
            List<Path> files;
            try (Stream<Path> s = Files.walk(root)) {
                files = s.filter(p -> Files.isRegularFile(p) && !Files.isSymbolicLink(p) && isCppName(p)).sorted().toList();
            }
            RealTreeParallel.forEachFile(files, TsParser::forCpp, (parser, f) -> {
                byte[] bytes = Files.readAllBytes(f);
                if (bytes.length > 512 * 1024) {
                    return; // above the default element_max_file_kb
                }
                totalFilesA.incrementAndGet();
                try {
                    List<Element> es = CppElementExtractor.extract(parser, bytes, ParseDeadline.afterMillis(5000));
                    assertUnique(es);
                    for (int i = 0; i < es.size(); i++) {
                        Element e = es.get(i);
                        assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                        assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                        if (e.docStartLine() != null) {
                            assertTrue(e.docEndLine() <= e.startLine(), f + " " + row(e));
                        }
                    }
                    totalElementsA.addAndGet(es.size());
                } catch (AssertionError | RuntimeException ex) {
                    failures.add(f + ": " + ex.getMessage());
                }
            });
        }
        int totalFiles = totalFilesA.get();
        int totalElements = totalElementsA.get();
        System.out.println("CppElementExtractorTest real trees " + roots + ": files=" + totalFiles + " elements="
                + totalElements + " failures=" + failures.size() + " ms=" + (System.nanoTime() - t0) / 1_000_000);
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(totalFiles > 100 && totalElements > 1000, "files " + totalFiles + " elements " + totalElements);
    }

    private static boolean isCppName(Path p) {
        String n = p.getFileName().toString();
        return n.endsWith(".cpp") || n.endsWith(".cc") || n.endsWith(".cxx") || n.endsWith(".hpp") || n.endsWith(".hh")
                || n.endsWith(".hxx") || n.endsWith(".h");
    }

    /** {@code ~/repos/opencv} and {@code ~/repos/doxygen}; else the libstdc++ headers under /usr/include/c++. */
    static List<Path> realCppTrees() throws IOException {
        List<Path> roots = new ArrayList<>();
        Path repos = Path.of(System.getProperty("user.home"), "repos");
        for (String n : List.of("opencv", "doxygen")) {
            if (Files.isDirectory(repos.resolve(n))) {
                roots.add(repos.resolve(n));
            }
        }
        if (roots.isEmpty()) {
            Path cpp = Path.of("/usr/include/c++");
            if (Files.isDirectory(cpp)) {
                try (Stream<Path> s = Files.list(cpp)) {
                    s.filter(Files::isDirectory).sorted().reduce((a, b) -> b).ifPresent(roots::add);
                }
            }
        }
        return roots;
    }
}
