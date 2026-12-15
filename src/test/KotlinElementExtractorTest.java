// @file_purpose Tests for KotlinElementExtractor: sample elements, qualified names, extension functions, constructors, properties, KDoc, return types, ERROR tolerance, uniqueness over a real Kotlin tree.
// @keywords KotlinElementExtractorTest realKotlinTree LYNX_REAL_TREE_DIR extension companion enum-entry data-class vararg kts expiredDeadline assertUnique KDoc
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
import lynxindex.parsing.KotlinElementExtractor;
import lynxindex.parsing.ParseDeadline;
import lynxindex.parsing.ParserRegistry;
import lynxindex.parsing.TsParser;
import org.junit.jupiter.api.Test;

class KotlinElementExtractorTest {
    private static final String SAMPLE = """
            @file:JvmName("X")
            package com.example.app

            import foo.Bar

            /**
             * A user.
             * @param name the name
             */
            @Serializable
            data class User(val name: String, var age: Int = 3, private val id: Long, vararg tags: String) : Base(), Named {
                /** the count */
                val count: Int = 0
                var label by lazy { "x" }
                constructor(a: String) : this(a, 1, 2L) { }
                init { println() }
                fun greet(other: User, vararg xs: String): String = "hi"
                suspend fun <T : Comparable<T>> sorted(l: List<T>, f: (Int) -> Unit): List<T> { return l }
                fun inferred() = 5
                fun block() { fun local() {}; class L }
                companion object Factory { const val X = 1; fun make(): User = TODO() }
                class Inner { fun f() {} }
                enum class Color { RED, GREEN(1) { override fun x() {} }; fun y() {} }
                val Int.double: Int get() = this * 2
                var p: Int
                    get() = 1
                    set(v) {}
            }
            interface Named { val name: String; fun hello(): Unit }
            fun interface Fn { fun run() }
            object Singleton : Named { override val name = "s" }
            annotation class Ann
            typealias Alias = List<String>
            // not a kdoc
            /** Shout. */
            // between
            fun String.shout(times: Int = 2): String = this
            fun <T> List<T>.second(): T? = get(1)
            val top: Int = 3
            val (a, b) = Pair(1, 2)
            fun `back tick`() {}
            class WithCompanion { companion object { } }
            """;

    private static List<Element> extract(String src) {
        return KotlinElementExtractor.extract(src.getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> names(List<Element> es) {
        List<String> out = new ArrayList<>();
        for (Element e : es) {
            out.add(e.kind() + " " + e.qualifiedName());
        }
        return out;
    }

    private static Element find(List<Element> es, String kind, String qname) {
        return es.stream().filter(e -> e.kind().equals(kind) && e.qualifiedName().equals(qname)).findFirst()
                .orElseThrow(() -> new AssertionError(kind + " " + qname + " not in " + names(es)));
    }

    @Test
    void sample_elementsAndNames() {
        List<Element> es = extract(SAMPLE);
        String p = "com.example.app.";
        assertEquals(List.of(
                "ns com.example.app",
                "cls " + p + "User",
                "ctor " + p + "User.constructor(String, Int, Long, vararg String)",
                "prp " + p + "User.name",
                "prp " + p + "User.age",
                "prp " + p + "User.id",
                "prp " + p + "User.count",
                "prp " + p + "User.label",
                "ctor " + p + "User.constructor(String)",
                "mth " + p + "User.greet(User, vararg String)",
                "mth " + p + "User.sorted(List<T>, (Int) -> Unit)",
                "mth " + p + "User.inferred()",
                "mth " + p + "User.block()",
                "cls " + p + "User.Factory",
                "prp " + p + "User.Factory.X",
                "mth " + p + "User.Factory.make()",
                "cls " + p + "User.Inner",
                "mth " + p + "User.Inner.f()",
                "enm " + p + "User.Color",
                "ev " + p + "User.Color.RED",
                "ev " + p + "User.Color.GREEN",
                "mth " + p + "User.Color.GREEN.x()",
                "mth " + p + "User.Color.y()",
                "prp " + p + "User.Int.double",
                "prp " + p + "User.p",
                "ifc " + p + "Named",
                "prp " + p + "Named.name",
                "mth " + p + "Named.hello()",
                "ifc " + p + "Fn",
                "mth " + p + "Fn.run()",
                "cls " + p + "Singleton",
                "prp " + p + "Singleton.name",
                "cls " + p + "Ann",
                "fn " + p + "String.shout(Int)",
                "fn " + p + "List<T>.second()",
                "prp " + p + "top",
                "prp " + p + "a",
                "prp " + p + "b",
                "fn " + p + "back tick()",
                "cls " + p + "WithCompanion",
                "cls " + p + "WithCompanion.Companion"),
                names(es));
    }

    @Test
    void returnTypes_asWrittenNullWhenInferred() {
        List<Element> es = extract(SAMPLE);
        String p = "com.example.app.";
        assertNull(es.get(0).returnType());
        assertEquals("String", find(es, "mth", p + "User.greet(User, vararg String)").returnType());
        assertEquals("List<T>", find(es, "mth", p + "User.sorted(List<T>, (Int) -> Unit)").returnType());
        assertNull(find(es, "mth", p + "User.inferred()").returnType());
        assertNull(find(es, "mth", p + "User.block()").returnType());
        assertEquals("Unit", find(es, "mth", p + "Named.hello()").returnType());
        assertEquals("T?", find(es, "fn", p + "List<T>.second()").returnType());
        assertEquals("Int", find(es, "prp", p + "User.count").returnType());
        assertNull(find(es, "prp", p + "User.label").returnType());
        assertNull(find(es, "prp", p + "Singleton.name").returnType());
        assertEquals("Int", find(es, "prp", p + "top").returnType());
        assertEquals(p + "User", find(es, "ctor", p + "User.constructor(String)").returnType());
        assertEquals("Int", find(es, "prp", p + "User.age").returnType());
        assertNull(find(es, "cls", p + "User").returnType());
    }

    @Test
    void parentsAndRanges() {
        List<Element> es = extract(SAMPLE);
        String p = "com.example.app.";
        Element user = find(es, "cls", p + "User");
        assertEquals(0, user.parentIndex());
        assertNull(es.get(0).parentIndex());
        assertEquals(10, user.startLine()); // the annotation line, doc excluded
        assertEquals(28, user.endLine());
        assertEquals(es.indexOf(user), find(es, "mth", p + "User.greet(User, vararg String)").parentIndex());
        Element make = find(es, "mth", p + "User.Factory.make()");
        assertEquals(es.indexOf(find(es, "cls", p + "User.Factory")), make.parentIndex());
        assertEquals(es.indexOf(find(es, "ev", p + "User.Color.GREEN")),
                find(es, "mth", p + "User.Color.GREEN.x()").parentIndex());
        // the primary constructor is the parameter list
        Element ctor = find(es, "ctor", p + "User.constructor(String, Int, Long, vararg String)");
        assertEquals(11, ctor.startLine());
        assertEquals(11, ctor.endLine());
    }

    @Test
    void kdoc() {
        List<Element> es = extract(SAMPLE);
        String p = "com.example.app.";
        Element user = find(es, "cls", p + "User");
        assertEquals("A user.\n@param name the name", user.docText());
        assertEquals(6, user.docStartLine());
        assertEquals(9, user.docEndLine());
        assertEquals("the count", find(es, "prp", p + "User.count").docText());
        Element shout = find(es, "fn", p + "String.shout(Int)");
        assertEquals("Shout.", shout.docText());
        assertNull(find(es, "fn", p + "List<T>.second()").docText());
        assertNull(find(es, "cls", p + "Ann").docText());
    }

    @Test
    void notElements_localsGettersInitTypealias() {
        List<String> n = names(extract(SAMPLE));
        assertTrue(n.stream().noneMatch(s -> s.contains("local") || s.endsWith(".L") || s.contains("Alias")
                || s.contains("get(") || s.contains("set(")), n.toString());
    }

    @Test
    void noPackage_noPrefix() {
        assertEquals(List.of("cls A", "fn f()", "prp v"), names(extract("class A\nfun f() {}\nval v = 1\n")));
    }

    @Test
    void ktsScript_declarationsOnly() {
        List<Element> es = extract("plugins { id(\"x\") }\nval a = 1\nfun f() = 2\nprintln(\"hi\")\n");
        assertEquals(List.of("prp a", "fn f()"), names(es));
    }

    @Test
    void enumWithConstructorAndTrailingComma() {
        List<Element> es = extract("enum class E(val v: Int) { A(1), B(2), }\n");
        assertEquals(List.of("enm E", "ctor E.constructor(Int)", "prp E.v", "ev E.A", "ev E.B"), names(es));
    }

    @Test
    void primaryConstructorOnlyWithParentheses() {
        assertEquals(List.of("cls A"), names(extract("class A { }\n")));
        assertEquals(List.of("cls Q", "ctor Q.constructor()"), names(extract("class Q private constructor()\n")));
    }

    @Test
    void emptyAndCommentOnlyFiles_giveNothing() {
        assertTrue(extract("").isEmpty());
        assertTrue(extract("// nothing\n").isEmpty());
    }

    @Test
    void mergeConflictMarkers_doNotFail() {
        List<Element> es = extract("class A {\n    fun a() {}\n<<<<<<< HEAD\n    fun b() {}\n=======\n    fun c() {}\n>>>>>>> branch\n}\nfun z() {}\n");
        assertTrue(names(es).contains("cls A"));
        assertTrue(names(es).stream().noneMatch(n -> n.contains("HEAD") || n.contains("branch")), names(es).toString());
    }

    @Test
    void notKotlin_throws() {
        assertThrows(KotlinElementExtractor.ExtractionException.class,
                () -> extract("{% for x in y %}\n<div class=\"a\">{{ x }}</div>\n{% endfor %}\n"));
    }

    @Test
    void sameLineDuplicateKey_failsTheFile() {
        assertThrows(KotlinElementExtractor.ExtractionException.class,
                () -> extract("class A { val x = 1; val x = 2 }\n"));
    }

    @Test
    void expiredDeadline_aborts() {
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> KotlinElementExtractor.extract(SAMPLE.getBytes(StandardCharsets.UTF_8), ParseDeadline.ofNanos(0, 7)));
        assertThrows(ParseDeadline.ParseTimeoutException.class,
                () -> KotlinElementExtractor.extract(SAMPLE.getBytes(StandardCharsets.UTF_8),
                        ParseDeadline.expiringAfterChecks(3, 7)));
    }

    @Test
    void parserCanBeReused() {
        try (TsParser p = TsParser.forKotlin()) {
            assertEquals(2, KotlinElementExtractor.extract(p, "fun a() {}\nfun b() {}\n".getBytes(StandardCharsets.UTF_8)).size());
            assertEquals(1, KotlinElementExtractor.extract(p, "class C\n".getBytes(StandardCharsets.UTF_8)).size());
        }
        assertEquals("kotlin@1", ParserRegistry.KOTLIN.name());
        assertEquals(KotlinElementExtractor.PARSER_VERSION, ParserRegistry.KOTLIN_PARSER_VERSION);
    }

    // ===== real tree =====

    private static void assertUnique(List<Element> es) {
        Set<String> seen = new HashSet<>();
        for (Element e : es) {
            assertTrue(seen.add(e.kind() + "|" + e.qualifiedName() + "|" + e.startLine()), "duplicate " + e.qualifiedName());
        }
    }

    /**
     * Real Kotlin tree: a directory of real sources given by the environment variable {@code LYNX_REAL_TREE_DIR} (read only).
     * Every file must extract without failure and without a duplicate key.
     */
    @Test
    void realKotlinTree_everyFileExtracts_keysAreUnique() throws IOException {
        String dir = System.getenv("LYNX_REAL_TREE_DIR");
        assumeTrue(dir != null && !dir.isBlank(), "skipped: set LYNX_REAL_TREE_DIR to a directory of real Kotlin sources to run this test");
        Path root = Path.of(dir);
        assumeTrue(Files.isDirectory(root), "skipped: LYNX_REAL_TREE_DIR is not a directory: " + root);
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> (p.toString().endsWith(".kt") || p.toString().endsWith(".kts"))
                    && Files.isRegularFile(p) && !Files.isSymbolicLink(p)).sorted().toList();
        }
        assumeTrue(files.size() > 100, "expected a large Kotlin tree under " + root + ", found " + files.size());
        int total = 0;
        int skippedLarge = 0;
        int empty = 0;
        long t0 = System.nanoTime();
        List<String> failures = new ArrayList<>();
        try (TsParser parser = TsParser.forKotlin()) {
            for (Path f : files) {
                if (Files.size(f) > 512 * 1024) {
                    skippedLarge++;
                    continue;
                }
                try {
                    List<Element> es = KotlinElementExtractor.extract(parser, Files.readAllBytes(f));
                    assertUnique(es);
                    for (int i = 0; i < es.size(); i++) {
                        Element e = es.get(i);
                        assertTrue(e.startLine() <= e.endLine(), f + " " + e.qualifiedName());
                        assertTrue(e.parentIndex() == null || e.parentIndex() < i, f + " " + e.qualifiedName());
                        if (e.docStartLine() != null) {
                            assertTrue(e.docEndLine() < e.startLine() || e.docEndLine() <= e.endLine(), f + " " + e.qualifiedName());
                        }
                    }
                    if (es.isEmpty()) {
                        empty++;
                    }
                    total += es.size();
                } catch (AssertionError | RuntimeException ex) {
                    failures.add(f + ": " + ex.getMessage());
                }
            }
        }
        System.out.println("KotlinElementExtractorTest real tree " + root + ": files=" + files.size() + " skippedLarge="
                + skippedLarge + " emptyResults=" + empty + " elements=" + total + " failures=" + failures.size()
                + " ms=" + (System.nanoTime() - t0) / 1_000_000);
        failures.stream().limit(30).forEach(x -> System.out.println("  FAIL " + x));
        assertTrue(failures.isEmpty(), failures.size() + " failures, first: " + failures.stream().limit(10).toList());
        assertTrue(total > 1000, "elements: " + total);
    }
}
