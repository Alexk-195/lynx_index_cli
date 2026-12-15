// @file_purpose Tests for RustElementExtractor: sample elements, crate:: qualified names, impl self types, trait-impl collision rule, doc and attribute rules, ERROR tolerance, uniqueness over a real Rust tree.
// @keywords RustElementExtractorTest realRustTree LYNX_REAL_TREE_DIR codewhale goose zed crate:: cfgBranches enumVariants expiredDeadline assertUnique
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
import lynxindex.parsing.RustElementExtractor;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Tag("slow")
class RustElementExtractorTest {
    private static final String SAMPLE = """
            //! Crate docs.
            use std::fmt;

            /// A client.
            #[derive(Debug, Clone)]
            pub(crate) struct Client<'a, T: Clone> where T: Send {
                /// The name.
                pub name: &'a str,
                count: u32,
            }

            /// Kinds of things.
            pub enum Kind {
                /// Plain.
                A,
                B(i32, String),
                C { x: i32, y: i32 },
            }

            pub mod net {
                /// A connection.
                pub trait Conn: Send {
                    const ID: u32;
                    type Out;
                    /// Sends.
                    fn send(&self, data: &[u8]) -> Result<(), Error>;
                    fn recv(&mut self) -> Vec<u8> { vec![] }
                }

                impl<'a, T: Clone> Client<'a, T> {
                    /// Connects.
                    pub async fn connect(&self, addr: &str, n: usize) -> Result<Self, Error> {
                        fn local() {}
                        todo!()
                    }
                }
            }

            /// Makes one.
            pub fn make(a: i32, (b, c): (i32, i32)) {}
            """;

    private static List<Element> extract(String src) {
        return RustElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(RustElementExtractorTest::row).toList();
    }

    private static List<String> names(List<Element> es) {
        return es.stream().map(e -> e.kind() + " " + e.qualifiedName()).toList();
    }

    private static Element find(List<Element> es, String kind, String qname) {
        return es.stream().filter(e -> e.kind().equals(kind) && e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError("missing " + kind + " " + qname + " in " + names(es)));
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + row(e));
        }
    }

    // ===== sample =====

    @Test
    void sample_yieldsModulesTypesVariantsTraitsAndMethods() {
        List<Element> es = extract(SAMPLE);
        assertEquals(List.of(
                "st|crate::Client|null|5-10|null",
                "fld|crate::Client::name|null|8-8|0",
                "fld|crate::Client::count|null|9-9|0",
                "enm|crate::Kind|null|13-18|null",
                "ev|crate::Kind::A|null|15-15|3",
                "ev|crate::Kind::B|null|16-16|3",
                "ev|crate::Kind::C|null|17-17|3",
                "fld|crate::Kind::C::x|null|17-17|6",
                "fld|crate::Kind::C::y|null|17-17|6",
                "ns|crate::net|null|20-37|null",
                "ifc|crate::net::Conn|null|22-28|9",
                "mth|crate::net::Conn::send(&[u8])|Result<(), Error>|26-26|10",
                "mth|crate::net::Conn::recv()|Vec<u8>|27-27|10",
                "mth|crate::net::Client::connect(&str, usize)|Result<Self, Error>|32-35|9",
                "fn|crate::make(i32, (i32, i32))|void|40-40|null"),
                rows(es));
    }

    @Test
    void sample_docsAndRanges() {
        List<Element> es = extract(SAMPLE);
        Element c = find(es, "st", "crate::Client");
        assertEquals("A client.", c.docText());
        assertEquals(4, c.docStartLine());
        assertEquals(4, c.docEndLine());
        assertEquals(5, c.startLine()); // starts at the attribute
        assertEquals("The name.", find(es, "fld", "crate::Client::name").docText());
        assertEquals("Plain.", find(es, "ev", "crate::Kind::A").docText());
        assertEquals("A connection.", find(es, "ifc", "crate::net::Conn").docText());
        assertEquals("Connects.", find(es, "mth", "crate::net::Client::connect(&str, usize)").docText());
        assertEquals("Makes one.", find(es, "fn", "crate::make(i32, (i32, i32))").docText());
        assertEquals("Kinds of things.", find(es, "enm", "crate::Kind").docText());
    }

    @Test
    void crateDocsInnerLineAbove_countsOnlyWhenDirectlyAboveAnItem() {
        assertNull(extract("//! Crate docs.\n\nfn a() {}\n").get(0).docText());
        assertEquals("Crate docs.", extract("//! Crate docs.\nfn a() {}\n").get(0).docText());
    }

    // ===== names =====

    @Test
    void emptyAndNoItemFiles_yieldNothing() {
        assertEquals(List.of(), extract(""));
        assertEquals(List.of(), extract("use a::b;\nconst X: i32 = 1;\n"));
    }

    @Test
    void nestedModules_nestInTheName_noMatterTheFileLocation() {
        List<Element> es = extract("mod outer {\n    pub mod inner {\n        pub struct Name;\n        pub fn f() {}\n    }\n}\nmod ext;\n");
        assertEquals(List.of("ns crate::outer", "ns crate::outer::inner", "st crate::outer::inner::Name",
                "fn crate::outer::inner::f()", "ns crate::ext"), names(es));
        assertEquals(List.of("null", "0", "1", "1", "null"),
                es.stream().map(e -> String.valueOf(e.parentIndex())).toList());
    }

    @Test
    void implSelfType_dropsGenericsLifetimesPathAndReferences() {
        String src = """
                impl<'a, T> Foo<'a, T> { fn a(&self) {} }
                impl a::b::Bar { fn b(self) {} }
                impl<T> Tr for &mut Vec<T> { fn c(&mut self) {} }
                impl dyn Dy { fn d(&self) {} }
                impl [u8] { fn e(&self) {} }
                impl<T> crate::x::Gen<T> { fn f() -> Self { todo!() } }
                """;
        assertEquals(List.of("mth crate::Foo::a()", "mth crate::Bar::b()", "mth crate::Vec::c()",
                "mth crate::Dy::d()", "mth crate::[u8]::e()", "mth crate::Gen::f()"), names(extract(src)));
    }

    @Test
    void implMethods_insideAModuleUseTheModulePrefix_andParentIsTheModule() {
        List<Element> es = extract("mod m {\n    struct S;\n    impl S {\n        fn go(&self, x: &str, y: Vec<u8>) -> u8 { 1 }\n    }\n}\n");
        assertEquals(List.of("ns crate::m", "st crate::m::S", "mth crate::m::S::go(&str, Vec<u8>)"), names(es));
        assertEquals(0, es.get(2).parentIndex());
        assertEquals("u8", es.get(2).returnType());
    }

    @Test
    void selfParameter_isNotPartOfTheSignature() {
        String src = "impl S {\n fn a(self) {}\n fn b(&self) {}\n fn c(&mut self) {}\n fn d(mut self, x: u8) {}\n fn e(self: Box<Self>) {}\n fn f(self: &Self, y: u8) {}\n}\n";
        assertEquals(List.of("crate::S::a()", "crate::S::b()", "crate::S::c()", "crate::S::d(u8)",
                "crate::S::e()", "crate::S::f(u8)"), extract(src).stream().map(Element::qualifiedName).toList());
    }

    @Test
    void parameterTypes_asWrittenWithoutNames() {
        String src = "fn g<T>(x: T, y: &'static mut [T; 3], z: *const u8, w: fn(i32) -> i32, f: impl Fn(i32) -> i32, mut n: usize, _: u8) where T: Copy {}\n";
        Element e = extract(src).get(0);
        assertEquals("crate::g(T, &'static mut [T; 3], *const u8, fn(i32) -> i32, impl Fn(i32) -> i32, usize, u8)",
                e.qualifiedName());
        assertEquals("void", e.returnType());
    }

    @Test
    void returnTypes_asWritten() {
        List<Element> es = extract("fn a() -> () {}\nfn b() -> Result<Vec<u8>,\n  Error> {}\nfn c() -> impl Iterator<Item = u8> {}\nfn d() {}\n");
        assertEquals(List.of("()", "Result<Vec<u8>, Error>", "impl Iterator<Item = u8>", "void"),
                es.stream().map(Element::returnType).toList());
    }

    @Test
    void modifiersAndVisibility_areNotPartOfTheName_butTheRangeStartsAtTheAttribute() {
        String src = "#[inline]\n#[must_use]\npub(crate) async unsafe fn f(x: u8) {}\n\nconst fn g() {}\npub(in crate::a) extern \"C\" fn h() {}\n";
        List<Element> es = extract(src);
        assertEquals(List.of("fn crate::f(u8)", "fn crate::g()", "fn crate::h()"), names(es));
        assertEquals(1, es.get(0).startLine());
        assertEquals(3, es.get(0).endLine());
        assertEquals(5, es.get(1).startLine());
    }

    // ===== kinds =====

    @Test
    void structs_unitTupleAndUnion() {
        List<Element> es = extract("struct U;\nstruct P(i32, pub String);\nunion V { a: i32, b: f32 }\n");
        assertEquals(List.of("st crate::U", "st crate::P", "st crate::V", "fld crate::V::a", "fld crate::V::b"),
                names(es));
    }

    @Test
    void enumVariants_tupleAndStructLike() {
        List<Element> es = extract("enum E { A = 1, B(i32), C { a: u8 }, }\n");
        assertEquals(List.of("enm crate::E", "ev crate::E::A", "ev crate::E::B", "ev crate::E::C", "fld crate::E::C::a"),
                names(es));
        assertEquals(List.of("null", "0", "0", "0", "3"), es.stream().map(e -> String.valueOf(e.parentIndex())).toList());
    }

    @Test
    void notElements_useConstStaticTypeMacroExternAssociatedAndLocalItems() {
        String src = """
                use std::fmt;
                const C: i32 = 1;
                static S: i32 = 1;
                type A = i32;
                macro_rules! m { () => { fn inner() {} } }
                m!();
                extern "C" { fn ext(x: i32); }
                trait T { const ID: u32; type Out; }
                impl X { const K: u8 = 1; type Q = u8; }
                fn outer() {
                    fn local() {}
                    struct L;
                    impl L { fn m() {} }
                }
                """;
        assertEquals(List.of("ifc crate::T", "fn crate::outer()"), names(extract(src)));
    }

    // ===== trait impls =====

    @Test
    void twoTraitImpls_sameMethodName_differByLine_traitIsNotInTheName() {
        String src = """
                struct X;
                impl fmt::Display for X {
                    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result { Ok(()) }
                }
                impl fmt::Debug for X {
                    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result { Ok(()) }
                }
                impl X {
                    fn fmt(&self, f: &mut fmt::Formatter<'_>) {}
                }
                """;
        List<Element> es = extract(src);
        assertEquals(List.of("st crate::X", "mth crate::X::fmt(&mut fmt::Formatter<'_>)",
                "mth crate::X::fmt(&mut fmt::Formatter<'_>)", "mth crate::X::fmt(&mut fmt::Formatter<'_>)"), names(es));
        assertEquals(List.of(3, 6, 9), es.subList(1, 4).stream().map(Element::startLine).toList());
        assertUnique(es);
    }

    @Test
    void twoTraitImpls_sameMethodOnOneLine_collide_soTheTraitIsAddedToTheName() {
        String src = "struct X;\nimpl A for X { fn run(&self) {} } impl B<u8> for X { fn run(&self) {} }\nimpl X { fn other() {} }\n";
        List<Element> es = extract(src);
        assertEquals(List.of("st crate::X", "mth crate::X::<A>::run()", "mth crate::X::<B<u8>>::run()",
                "mth crate::X::other()"), names(es));
        assertUnique(es);
    }

    @Test
    void collidingInherentAndTraitMethod_onlyTheTraitOneIsQualified() {
        List<Element> es = extract("impl X { fn run() {} } impl A for X { fn run() {} }\n");
        assertEquals(List.of("mth crate::X::run()", "mth crate::X::<A>::run()"), names(es));
    }

    @Test
    void identicalTraitImplsOnOneLine_failAsDuplicate() {
        assertThrows(RustElementExtractor.ExtractionException.class,
                () -> extract("impl A for X { fn run() {} } impl A for X { fn run() {} }\n"));
    }

    @Test
    void genericTraitImpls_differentParameterTypes_keepPlainNames() {
        String src = "impl From<A> for X {\n    fn from(a: A) -> Self { X }\n}\nimpl From<B> for X {\n    fn from(b: B) -> Self { X }\n}\n";
        assertEquals(List.of("crate::X::from(A)", "crate::X::from(B)"),
                extract(src).stream().map(Element::qualifiedName).toList());
    }

    // ===== cfg =====

    @Test
    void cfgBranches_areBothIndexed() {
        String src = "#[cfg(unix)]\nfn f() {}\n#[cfg(not(unix))]\nfn f() {}\n#[cfg(a)]\nstruct S;\n#[cfg(b)]\nstruct S;\n";
        List<Element> es = extract(src);
        assertEquals(List.of("fn crate::f()", "fn crate::f()", "st crate::S", "st crate::S"), names(es));
        assertEquals(List.of(1, 3, 5, 7), es.stream().map(Element::startLine).toList());
        assertUnique(es);
    }

    // ===== docs =====

    @Test
    void lineDocs_runDirectlyAbove_attributesBetweenAreAllowed() {
        String src = "/// First.\n/// Second.\n#[inline]\n#[allow(x)]\nfn a() {}\n";
        Element e = extract(src).get(0);
        assertEquals("First.\nSecond.", e.docText());
        assertEquals(1, e.docStartLine());
        assertEquals(2, e.docEndLine());
        assertEquals(3, e.startLine());
    }

    @Test
    void lineDocs_blankLineDetaches_plainAndQuadrupleSlashNever() {
        assertNull(extract("/// Doc.\n\nfn a() {}\n").get(0).docText());
        assertNull(extract("// plain\nfn a() {}\n").get(0).docText());
        assertNull(extract("//// four\nfn a() {}\n").get(0).docText());
        assertEquals("Doc.", extract("//// four\n/// Doc.\nfn a() {}\n").get(0).docText());
        assertEquals("Doc.", extract("// plain\n/// Doc.\nfn a() {}\n").get(0).docText());
        assertNull(extract("/// Doc.\n// plain\nfn a() {}\n").get(0).docText());
    }

    @Test
    void innerLineDocs_countLikeOuterOnes() {
        assertEquals("Inner.\nOuter.", extract("//! Inner.\n/// Outer.\nfn a() {}\n").get(0).docText());
    }

    @Test
    void blockDocs_textAndRange() {
        String src = "/**\n * First line.\n * Second line.\n */\nfn a() {}\n\n/*! inner */\n\nfn b() {}\n\n/** one */ fn c() {}\n";
        List<Element> es = extract(src);
        assertEquals("First line.\nSecond line.", es.get(0).docText());
        assertEquals(1, es.get(0).docStartLine());
        assertEquals(4, es.get(0).docEndLine());
        assertEquals("inner", es.get(1).docText()); // blank lines do not detach a block doc (as Java)
        assertEquals("one", es.get(2).docText());
    }

    @Test
    void plainBlockComments_tripleStarAndEmptyBlock_areNoDocs() {
        assertNull(extract("/* plain */\nfn a() {}\n").get(0).docText());
        assertNull(extract("/*** banner ***/\nfn a() {}\n").get(0).docText());
        assertNull(extract("/**/\nfn a() {}\n").get(0).docText());
    }

    @Test
    void trailingComment_ofThePreviousItem_isNotADoc() {
        List<Element> es = extract("struct A; /// trailing\nstruct B;\n");
        assertNull(es.get(1).docText());
    }

    @Test
    void docAttribute_isIgnored() {
        assertNull(extract("#[doc = \"text\"]\nfn a() {}\n").get(0).docText());
    }

    @Test
    void docs_ofFieldsVariantsAndTraitMethods_withAttributes() {
        String src = "enum E {\n    /// va\n    #[default]\n    A,\n}\nstruct S {\n    /// fa\n    #[serde(x)]\n    f: u8,\n}\n";
        List<Element> es = extract(src);
        assertEquals("va", find(es, "ev", "crate::E::A").docText());
        assertEquals(3, find(es, "ev", "crate::E::A").startLine());
        assertEquals("fa", find(es, "fld", "crate::S::f").docText());
    }

    // ===== robustness =====

    @Test
    void brokenItems_areSkipped_theRestIsExtracted() {
        String src = "fn good() {}\nfn broken( {\nstruct After;\n";
        List<Element> es = extract(src);
        assertTrue(names(es).contains("fn crate::good()"), names(es).toString());
    }

    @Test
    void junk_throws_butAFileOfOnlyUsesIsEmpty() {
        assertThrows(RustElementExtractor.ExtractionException.class, () -> extract("@@@ ### not rust\n"));
        assertEquals(List.of(), extract("use a::b;\n"));
    }

    @Test
    void includeDataFile_topLevelExpression_isAnEmptyListNotAFailure() {
        assertEquals(List.of(), extract("// generated\n[\n    (8,8,8),\n    (12,34,56)\n]\n"));
    }

    @Test
    void expiredDeadline_stopsTheExtraction() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append("struct S").append(i).append(" { a: u8 }\nfn f").append(i).append("() {}\n");
        }
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> RustElementExtractor.extract(sb.toString().getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.expiringAfterChecks(50, 1000L)));
    }

    @Test
    void registry_hasTheRustEntry() {
        assertEquals("rust@" + RustElementExtractor.PARSER_VERSION, ParserRegistry.RUST.name());
        assertSame(ParserRegistry.RUST, ParserRegistry.forPath("src/lib.rs", null));
    }

    // ===== real tree =====

    /**
     * Real Rust tree: a directory of real sources given by the environment variable {@code LYNX_REAL_TREE_DIR} (read only;
     * codewhale, goose, jcode, zed and others). Every file must extract without failure and without a duplicate key.
     */
    @Test
    void realRustTree_everyFileExtracts_keysAreUnique() throws Exception {
        String dir = System.getenv("LYNX_REAL_TREE_DIR");
        assumeTrue(dir != null && !dir.isBlank(), "skipped: set LYNX_REAL_TREE_DIR to a directory of real Rust sources to run this test");
        Path root = Path.of(dir);
        assumeTrue(Files.isDirectory(root), "skipped: LYNX_REAL_TREE_DIR is not a directory: " + root);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            // hermes_agent/contributors/emails/ holds one-line text files named after e-mail addresses
            // (d@rko.rs contains "darko-mesaros"): not Rust, correctly a failure, so not part of the tree.
            files = s.filter(p -> p.toString().endsWith(".rs") && Files.isRegularFile(p)
                    && !Files.isSymbolicLink(p) && !p.toString().contains("/contributors/emails/")).sorted().toList();
        }
        assumeTrue(files.size() > 100, "expected a large Rust tree under " + root + ", found " + files.size());
        AtomicInteger totalA = new AtomicInteger();
        AtomicInteger skippedLargeA = new AtomicInteger();
        AtomicInteger emptyA = new AtomicInteger();
        long t0 = System.nanoTime();
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        RealTreeParallel.forEachFile(files, TsParser::forRust, (parser, f) -> {
            if (Files.size(f) > 512 * 1024) {
                skippedLargeA.incrementAndGet();
                return;
            }
            try {
                List<Element> es = RustElementExtractor.extract(parser, Files.readAllBytes(f));
                assertUnique(es);
                for (int i = 0; i < es.size(); i++) {
                    Element e = es.get(i);
                    assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                    assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                    if (e.docStartLine() != null) {
                        assertTrue(e.docEndLine() < e.startLine(), f + " " + row(e));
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
        System.out.println("RustElementExtractorTest real tree " + root + ": files=" + files.size() + " skippedLarge="
                + skippedLarge + " emptyResults=" + empty + " elements=" + total + " failures=" + failures.size()
                + " ms=" + (System.nanoTime() - t0) / 1_000_000);
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(total > 1000, "elements: " + total);
    }
}
