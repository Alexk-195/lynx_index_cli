// @file_purpose Tests for JavaElementExtractor: exact element list of a sample, constructors, anonymous and local classes, doc comments, ERROR tolerance, uniqueness over src/.
// @keywords JavaElementExtractorTest PARSER_VERSION ownSourceTree anonymousClasses enumConstantBody recordCompactConstructor syntaxError unparsableFile docComment
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import lynxindex.parsing.Element;
import lynxindex.parsing.JavaElementExtractor;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

class JavaElementExtractorTest {
    private static final String SAMPLE = """
            package com.acme;

            /** Outer type. */
            public class Outer {
                private int a, b;

                public Outer(int x) {
                }

                /**
                 * Runs.
                 */
                @Override
                public void run(int n, List<String> items) {
                }

                // not a doc
                String run(String... names) {
                    return null;
                }

                static class Inner {
                    void go() {
                    }
                }

                interface Shape {
                    double area();
                }

                enum Color {
                    RED,
                    GREEN
                }

                record Point(int x, int y) {
                }
            }
            """;

    private static List<Element> extract(String src) {
        return JavaElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    /** kind|qualified_name|return_type|start-end|parent */
    private static String row(Element e) {
        return e.kind() + "|" + e.qualifiedName() + "|" + e.returnType() + "|" + e.startLine() + "-" + e.endLine()
                + "|" + e.parentIndex();
    }

    private static List<String> rows(List<Element> es) {
        return es.stream().map(JavaElementExtractorTest::row).toList();
    }

    @Test
    void sample_yieldsExactlyTheExpectedList() {
        List<String> expected = List.of(
                "ns|com.acme|null|1-1|null",
                "cls|com.acme.Outer|null|4-38|0",
                "fld|com.acme.Outer.a|null|5-5|1",
                "fld|com.acme.Outer.b|null|5-5|1",
                "ctor|com.acme.Outer.Outer(int)|com.acme.Outer|7-8|1",
                "mth|com.acme.Outer.run(int, List<String>)|void|13-15|1",
                "mth|com.acme.Outer.run(String...)|String|18-20|1",
                "cls|com.acme.Outer.Inner|null|22-25|1",
                "mth|com.acme.Outer.Inner.go()|void|23-24|7",
                "ifc|com.acme.Outer.Shape|null|27-29|1",
                "mth|com.acme.Outer.Shape.area()|double|28-28|9",
                "enm|com.acme.Outer.Color|null|31-34|1",
                "ev|com.acme.Outer.Color.RED|null|32-32|11",
                "ev|com.acme.Outer.Color.GREEN|null|33-33|11",
                "cls|com.acme.Outer.Point|null|36-37|1");
        assertEquals(expected, rows(extract(SAMPLE)));
    }

    @Test
    void sample_constructorReturnTypeIsClassQualifiedName() {
        Element ctor = extract(SAMPLE).stream().filter(e -> e.kind().equals("ctor")).findFirst().orElseThrow();
        assertEquals("com.acme.Outer", ctor.returnType());
    }

    @Test
    void sample_nonCallablesHaveNullReturnType_callablesNever() {
        for (Element e : extract(SAMPLE)) {
            boolean callable = e.kind().equals("mth") || e.kind().equals("ctor");
            assertEquals(callable, e.returnType() != null, e.qualifiedName());
        }
    }

    @Test
    void sample_noDuplicateKeys() {
        assertUnique(extract(SAMPLE));
    }

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()),
                    "duplicate " + row(e));
        }
    }

    @Test
    void anonymousClasses_areNumberedInSourceOrder_localClassUsesMethodName() {
        String src = """
                package p;
                class A {
                    Object f = new Object() {
                        int q;
                    };
                    void m(int k) {
                        Runnable r = new Runnable() {
                            public void run() {
                            }
                        };
                        class Local {
                            void x() {
                            }
                        }
                        Runnable lambda = () -> { };
                    }
                }
                class B {
                    Object g = new Object() { };
                }
                """;
        List<Element> es = extract(src);
        assertEquals(List.of(
                "ns|p|null|1-1|null",
                "cls|p.A|null|2-17|0",
                "fld|p.A.f|null|3-5|1",
                "cls|p.A$1|null|3-5|2",
                "fld|p.A$1.q|null|4-4|3",
                "mth|p.A.m(int)|void|6-16|1",
                "cls|p.A$2|null|7-10|5",
                "mth|p.A$2.run()|void|8-9|6",
                "cls|p.A.m(int).Local|null|11-14|5",
                "mth|p.A.m(int).Local.x()|void|12-13|8",
                "cls|p.B|null|18-20|0",
                "fld|p.B.g|null|19-19|10",
                "cls|p.B$1|null|19-19|11"), rows(es));
        assertUnique(es);
    }

    @Test
    void enumConstantBody_isAnonymousClassOfTheEnum() {
        List<Element> es = extract("""
                enum E {
                    A, B { void q() { } };
                    void f() { }
                }
                """);
        assertEquals(List.of(
                "enm|E|null|1-4|null",
                "ev|E.A|null|2-2|0",
                "ev|E.B|null|2-2|0",
                "cls|E$1|null|2-2|2",
                "mth|E$1.q()|void|2-2|3",
                "mth|E.f()|void|3-3|0"), rows(es).subList(0, 6));
    }

    @Test
    void docComment_setForDocumented_nullForUndocumentedAndLineCommentOnly() {
        List<Element> es = extract("""
                class D {
                    /**
                     * Does it.
                     *   indented
                     */
                    void documented() { }

                    void plain() { }

                    // just a line comment
                    void lineOnly() { }

                    /** one line */
                    int field;
                }
                """);
        Element doc = es.get(1);
        assertEquals("Does it.\n  indented", doc.docText());
        assertEquals(2, doc.docStartLine());
        assertEquals(5, doc.docEndLine());
        assertEquals(6, doc.startLine());
        for (int i : new int[] {2, 3}) {
            assertNull(es.get(i).docText(), es.get(i).qualifiedName());
            assertNull(es.get(i).docStartLine());
            assertNull(es.get(i).docEndLine());
        }
        assertEquals("one line", es.get(4).docText());
        assertEquals(13, es.get(4).docStartLine());
    }

    @Test
    void annotatedDocumentedMethod_startsAtAnnotation_docEndsBefore() {
        List<Element> es = extract("""
                class D {
                    /** Doc. */
                    @Override
                    @SuppressWarnings("x")
                    public String toString() {
                        return "";
                    }
                }
                """);
        Element m = es.get(1);
        assertEquals(3, m.startLine());
        assertEquals(7, m.endLine());
        assertEquals(2, m.docEndLine());
        assertTrue(m.docEndLine() < m.startLine());
    }

    @Test
    void docOfClass_andOfEnumValue_andPackageHeaderIgnored() {
        List<Element> es = extract("""
                package q;
                /** Type doc. */
                @Deprecated
                enum K {
                    /** First. */
                    ONE,
                    TWO
                }
                """);
        assertEquals("Type doc.", es.get(1).docText());
        assertEquals(3, es.get(1).startLine());
        assertEquals("First.", es.get(2).docText());
        assertNull(es.get(3).docText());
    }

    @Test
    void genericsArraysVarargsAndTypeParameters_asWritten() {
        List<Element> es = extract("""
                class G {
                    <T extends Comparable<T>> T max(Map<String,
                            List<T>> m, final int[] a, long b[], T... rest) { return null; }
                    G(java.util.List<String>... lists) { }
                }
                """);
        assertEquals("G.max(Map<String, List<T>>, int[], long[], T...)", es.get(1).qualifiedName());
        assertEquals("T", es.get(1).returnType());
        assertEquals("G.G(java.util.List<String>...)", es.get(2).qualifiedName());
    }

    @Test
    void interfaceAndAnnotationMembers() {
        List<Element> es = extract("""
                @interface Ann {
                    String value() default "";
                    int K = 1;
                }
                interface I {
                    int MAX = 3, MIN = 1;
                    default void d() { }
                }
                """);
        assertEquals(List.of(
                "ifc|Ann|null|1-4|null",
                "mth|Ann.value()|String|2-2|0",
                "fld|Ann.K|null|3-3|0",
                "ifc|I|null|5-8|null",
                "fld|I.MAX|null|6-6|3",
                "fld|I.MIN|null|6-6|3",
                "mth|I.d()|void|7-7|3"), rows(es));
    }

    @Test
    void recordCompactConstructor_usesComponentTypes() {
        List<Element> es = extract("""
                record R(int a, String... b) {
                    R {
                    }
                }
                """);
        assertEquals("R.R(int, String...)", es.get(1).qualifiedName());
        assertEquals("R", es.get(1).returnType());
    }

    @Test
    void noPackage_namesAreRelativeToTopLevelType() {
        List<Element> es = extract("class Z { void a() { } }");
        assertEquals(List.of("cls|Z|null|1-1|null", "mth|Z.a()|void|1-1|0"), rows(es));
    }

    @Test
    void syntaxError_stillYieldsElementsOutsideTheError() {
        List<Element> es = extract("""
                package e;
                class Ok {
                    void before() { }
                    void broken( { int = ; ]]
                    void after() { }
                }
                class Second {
                    void fine() { }
                }
                """);
        List<String> names = es.stream().map(Element::qualifiedName).toList();
        assertTrue(names.contains("e.Ok.before()"), names.toString());
        assertTrue(names.contains("e.Second"), names.toString());
        assertTrue(names.contains("e.Second.fine()"), names.toString());
    }

    @Test
    void garbageInTheMiddleOfAFile_doesNotThrow() {
        List<Element> es = extract("""
                class First { void a() { } }
                @@@ ### !!!
                class Last { void z() { } }
                class K { void q( { int = ; ]] void r() { } }
                """);
        List<String> names = es.stream().map(Element::qualifiedName).toList();
        assertTrue(names.contains("First.a()"), names.toString());
        // the garbage swallows the header of "Last" (Tree-sitter recovery), but later declarations survive
        assertTrue(names.contains("K"), names.toString());
        assertFalse(names.contains("Last.z()"), names.toString());
    }

    @Test
    void unparsableFile_throws() {
        assertThrows(JavaElementExtractor.ExtractionException.class,
                () -> extract("@@@ ### this is not java at all ((("));
        assertThrows(JavaElementExtractor.ExtractionException.class, () -> JavaElementExtractor.extract(
                new byte[] {(byte) 0xff, (byte) 0xfe, 0, 1, 2, 3, '(', '(', ')'}));
    }

    @Test
    void emptyOrImportOnlyFile_yieldsNoElementsAndDoesNotThrow() {
        assertEquals(List.of(), extract(""));
        assertEquals(List.of(), extract("import java.util.List;\n"));
        assertEquals(List.of(), extract("// only a comment\n"));
    }

    @Test
    void utf8Content_linesStayCorrect() {
        List<Element> es = extract("class U {\n    String s = \"äöü €\";\n    void m() { }\n}\n");
        assertEquals(3, es.get(2).startLine());
    }

    @Test
    void reusableParser_andNoLeakedHandles() {
        int before = lynxindex.parsing.TreeSitter.liveHandles();
        try (TsParser p = TsParser.forJava()) {
            byte[] b = SAMPLE.getBytes(StandardCharsets.UTF_8);
            assertEquals(JavaElementExtractor.extract(p, b), JavaElementExtractor.extract(p, b));
        }
        assertEquals(before, lynxindex.parsing.TreeSitter.liveHandles());
    }

    @Test
    void versionConstantHasASingleSource() {
        assertEquals(JavaElementExtractor.PARSER_VERSION, ParserRegistry.JAVA_PARSER_VERSION);
        assertEquals("java@" + JavaElementExtractor.PARSER_VERSION, ParserRegistry.JAVA.name());
    }

    @Test
    void extractorHasNoDatabaseDependency() throws IOException {
        for (String f : new String[] {"JavaElementExtractor", "Element"}) {
            String src = Files.readString(Path.of("src/lynxindex/parsing/" + f + ".java"));
            assertFalse(src.contains("java.sql"), f);
            assertFalse(src.matches("(?s).*import\\s+lynxindex\\.(?!parsing\\.)[A-Za-z].*"), f);
        }
    }

    @Test
    void ownSourceTree_everyFileParsesAndKeysAreUnique() throws IOException {
        List<Path> files;
        try (Stream<Path> s = Files.walk(Path.of("src"))) {
            files = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        assertTrue(files.size() > 100, "expected a large tree, found " + files.size());
        int total = 0;
        List<String> failures = new ArrayList<>();
        try (TsParser parser = TsParser.forJava()) {
            for (Path f : files) {
                try {
                    List<Element> es = JavaElementExtractor.extract(parser, Files.readAllBytes(f));
                    assertUnique(es);
                    for (int i = 0; i < es.size(); i++) {
                        Element e = es.get(i);
                        assertTrue(e.startLine() <= e.endLine(), f + " " + row(e));
                        assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + row(e));
                        if (e.docStartLine() != null && !e.kind().equals("fld")) {
                            assertTrue(e.docEndLine() <= e.startLine(), f + " " + row(e));
                        }
                    }
                    total += es.size();
                } catch (AssertionError | RuntimeException ex) {
                    failures.add(f + ": " + ex.getMessage());
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
        assertTrue(total > 1000, "elements: " + total);
    }
}
