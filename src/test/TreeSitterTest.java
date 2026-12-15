// @file_purpose Tests for the Tree-sitter FFM wrapper: node types, 1-based lines, UTF-8, no native leak, missing library error.
// @keywords TreeSitterTest TsParser forRust forPython forKotlin forJavascript forTypescript forTsx tree_sitter_tsx forC class_declaration method_declaration translation_unit struct_specifier function_definition liveHandles VmRSS umlaut lynx.treesitter.dir
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import lynxindex.parsing.TreeSitter;
import lynxindex.parsing.TreeSitterDump;
import lynxindex.parsing.TreeSitterException;
import lynxindex.parsing.TsNode;
import lynxindex.parsing.TsParser;
import lynxindex.parsing.TsTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Native tests run against the committed libraries (external/tree-sitter/linux-x86_64); run.sh passes
 * -Dlynx.treesitter.dir, and without it the default layout next to build/ is used. They never skip.
 */
class TreeSitterTest {
    private static final String SAMPLE = """
            package demo;

            public class Alpha {
                int x;

                void one() {
                }

                int two(int a) {
                    return a;
                }
            }

            interface Beta {
                void run();
            }
            """;

    private static void collect(TsNode n, List<String> out) {
        out.add(n.toString());
        for (TsNode c : n.namedChildren()) {
            collect(c, out);
        }
    }

    private static List<String> nodes(String source) {
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forJava(); TsTree t = p.parse(source)) {
            collect(t.root(), out);
        }
        return out;
    }

    @Test
    void knownClassesAndMethods_haveExpectedTypesAndLines() {
        List<String> n = nodes(SAMPLE);
        assertTrue(n.contains("program[1-16]"), n.toString());
        assertTrue(n.contains("class_declaration[3-12]"), n.toString());
        assertTrue(n.contains("method_declaration[6-7]"), n.toString());
        assertTrue(n.contains("method_declaration[9-11]"), n.toString());
        assertTrue(n.contains("interface_declaration[14-16]"), n.toString());
        assertTrue(n.contains("field_declaration[4-4]"), n.toString());
    }

    @Test
    void byteRangesCoverNodeText() {
        byte[] src = SAMPLE.getBytes(StandardCharsets.UTF_8);
        try (TsParser p = TsParser.forJava(); TsTree t = p.parse(src)) {
            TsNode cls = t.root().namedChildren().stream()
                    .filter(c -> c.type().equals("class_declaration")).findFirst().orElseThrow();
            String text = new String(src, cls.startByte(), cls.endByte() - cls.startByte(), StandardCharsets.UTF_8);
            assertTrue(text.startsWith("public class Alpha"));
            assertTrue(text.endsWith("}"));
            assertFalse(cls.hasError());
        }
    }

    @Test
    void nonAsciiText_givesCorrectLineNumbers() {
        String src = "// Grüße aus München, schöne Umlaute äöüß\n"
                + "class Ü {\n"
                + "    String s = \"Größe ä\";\n"
                + "    void f() {}\n"
                + "}\n";
        List<String> n = nodes(src);
        assertTrue(n.contains("comment[1-1]") || n.contains("line_comment[1-1]"), n.toString());
        assertTrue(n.contains("class_declaration[2-5]"), n.toString());
        assertTrue(n.contains("field_declaration[3-3]"), n.toString());
        assertTrue(n.contains("method_declaration[4-4]"), n.toString());
        // byte offsets are UTF-8 bytes, larger than the char count
        try (TsParser p = TsParser.forJava(); TsTree t = p.parse(src)) {
            TsNode cls = t.root().namedChildren().get(1);
            assertEquals(src.substring(0, src.indexOf("class")).getBytes(StandardCharsets.UTF_8).length,
                    cls.startByte());
        }
    }

    /**
     * Leak check: 1000 parses with parser and tree closed each time. Two methods: the exact count of
     * open native handles ({@link TreeSitter#liveHandles()}, must be 0) and the resident set size from
     * /proc/self/status after a warm-up (growth must stay small).
     */
    @Test
    void parsingManyFiles_doesNotGrowNativeMemory() throws IOException {
        byte[] src = SAMPLE.repeat(20).getBytes(StandardCharsets.UTF_8);
        int base = TreeSitter.liveHandles();
        for (int i = 0; i < 200; i++) {
            parseOnce(src);
        }
        long before = rssKb();
        for (int i = 0; i < 1000; i++) {
            parseOnce(src);
        }
        long after = rssKb();
        assertEquals(base, TreeSitter.liveHandles(), "parsers/trees left open");
        if (before > 0) {
            assertTrue(after - before < 20_000, "RSS grew by " + (after - before) + " kB");
        }
    }

    private static void parseOnce(byte[] src) {
        try (TsParser p = TsParser.forJava(); TsTree t = p.parse(src)) {
            assertEquals("program", t.root().type());
            t.root().namedChildren();
        }
    }

    private static long rssKb() throws IOException {
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith("VmRSS:")) {
                return Long.parseLong(line.replaceAll("\\D+", ""));
            }
        }
        return -1;
    }

    @Test
    void dumpPrintsNamedNodes(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("A.java");
        Files.writeString(f, SAMPLE);
        String out = TreeSitterDump.dump(f);
        assertTrue(out.startsWith("program 1-16\n"), out);
        assertTrue(out.contains("  class_declaration 3-12\n"), out);
    }

    @Test
    void missingGrammarLibrary_namesThePath(@TempDir Path dir) {
        Path missing = dir.resolve("nope").resolve("libtree-sitter-java.so");
        TreeSitterException e = assertThrows(TreeSitterException.class,
                () -> TreeSitter.loadLanguage(missing, "tree_sitter_java"));
        assertTrue(e.getMessage().contains(missing.toString()), e.getMessage());
    }

    @Test
    void notALibraryFile_namesThePath(@TempDir Path dir) throws IOException {
        Path bad = dir.resolve("bad.so");
        Files.writeString(bad, "not an elf file");
        TreeSitterException e = assertThrows(TreeSitterException.class,
                () -> TreeSitter.loadLanguage(bad, "tree_sitter_java"));
        assertTrue(e.getMessage().contains(bad.toString()), e.getMessage());
    }

    @Test
    void libraryDir_isThePlatformLayoutAndHoldsAllLibraries() {
        assertTrue(TreeSitter.isAvailable(), "no libraries in " + TreeSitter.libraryDir());
        assertTrue(TreeSitter.libraryDir().endsWith(Path.of("external", "tree-sitter", TreeSitter.platform())),
                TreeSitter.libraryDir().toString());
        for (String n : List.of("tree-sitter", "tree-sitter-java", "tree-sitter-c", "tree-sitter-cpp", "tree-sitter-go", "tree-sitter-rust", "tree-sitter-python", "tree-sitter-kotlin", "tree-sitter-javascript", "tree-sitter-typescript", "tree-sitter-tsx")) {
            assertTrue(Files.isRegularFile(TreeSitter.libraryPath(n)), TreeSitter.libraryPath(n).toString());
        }
    }

    @Test
    void cGrammar_yieldsFunctionAndStructNodes() {
        String src = "#include <stdio.h>\n\nstruct S {\n    int a;\n};\n\nint main(void) {\n    return 0;\n}\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forC(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("translation_unit[1-9]"), out.toString());
        assertTrue(out.contains("struct_specifier[3-5]"), out.toString());
        assertTrue(out.contains("function_definition[7-9]"), out.toString());
    }

    @Test
    void cppGrammar_yieldsNamespaceClassAndQualifiedFunctionNodes() {
        String src = "namespace n {\nclass K {\n};\n}\n\nvoid n::K::f() const {}\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forCpp(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("namespace_definition[1-4]"), out.toString());
        assertTrue(out.contains("class_specifier[2-3]"), out.toString());
        assertTrue(out.contains("qualified_identifier[6-6]"), out.toString());
    }

    @Test
    void typescriptGrammar_yieldsInterfaceClassAndTypeAssertionNodes() {
        String src = "interface I { a: string }\nclass K<T> { m(x: T): void {} }\nconst c = <I>o;\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forTypescript(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
            assertFalse(t.root().hasError());
        }
        assertTrue(out.contains("interface_declaration[1-1]"), out.toString());
        assertTrue(out.contains("class_declaration[2-2]"), out.toString());
        assertTrue(out.contains("method_definition[2-2]"), out.toString());
        assertTrue(out.contains("type_assertion[3-3]"), out.toString());
    }

    @Test
    void tsxGrammar_parsesJsx_andTheTypescriptGrammarDoesNot() {
        String src = "const e = <div className=\"a\">{x}</div>;\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forTsx(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
            assertFalse(t.root().hasError());
        }
        assertTrue(out.contains("jsx_element[1-1]"), out.toString());
        try (TsParser p = TsParser.forTypescript(); TsTree t = p.parse(src)) {
            assertTrue(t.root().hasError());
        }
    }

    @Test
    void rustGrammar_yieldsStructImplAndFunctionNodes() {
        String src = "struct S {\n    a: u8,\n}\n\nimpl S {\n    fn f(&self) {}\n}\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forRust(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("source_file[1-7]"), out.toString());
        assertTrue(out.contains("struct_item[1-3]"), out.toString());
        assertTrue(out.contains("impl_item[5-7]"), out.toString());
        assertTrue(out.contains("function_item[6-6]"), out.toString());
    }

    @Test
    void pythonGrammar_yieldsClassFunctionAndDocstringNodes() {
        String src = "class C:\n    def f(self):\n        \"\"\"d\"\"\"\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forPython(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("module[1-3]"), out.toString());
        assertTrue(out.contains("class_definition[1-3]"), out.toString());
        assertTrue(out.contains("function_definition[2-3]"), out.toString());
        assertTrue(out.contains("string[3-3]"), out.toString());
    }

    @Test
    void kotlinGrammar_yieldsClassFunctionAndPropertyNodes() {
        String src = "package p\nclass C {\n    val v = 1\n    fun f() {}\n}\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forKotlin(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("source_file[1-5]"), out.toString());
        assertTrue(out.contains("class_declaration[2-5]"), out.toString());
        assertTrue(out.contains("property_declaration[3-3]"), out.toString());
        assertTrue(out.contains("function_declaration[4-4]"), out.toString());
    }

    @Test
    void javascriptGrammar_yieldsClassFunctionAndJsxNodes() {
        String src = "class C {\n  m() {}\n}\nconst v = <a b=\"1\">x</a>;\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forJavascript(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("program[1-4]"), out.toString());
        assertTrue(out.contains("class_declaration[1-3]"), out.toString());
        assertTrue(out.contains("method_definition[2-2]"), out.toString());
        assertTrue(out.contains("jsx_element[4-4]"), out.toString());
    }

    @Test
    void goGrammar_yieldsPackageTypeAndMethodNodes() {
        String src = "package p\n\ntype S struct {\n\tA int\n}\n\nfunc (s *S) F() {}\n";
        List<String> out = new ArrayList<>();
        try (TsParser p = TsParser.forGo(); TsTree t = p.parse(src)) {
            collect(t.root(), out);
        }
        assertTrue(out.contains("package_clause[1-1]"), out.toString());
        assertTrue(out.contains("struct_type[3-5]"), out.toString());
        assertTrue(out.contains("method_declaration[7-7]"), out.toString());
    }
}
