// @file_purpose Tests for the read_element tool (ticket 2443): doc comment included per language, ambiguity, path, max_lines cut, missing file
// @keywords ReadElementTest read_element ElementQueries FileLines doc comment javadoc docstring Go Rust TypeScript max_lines setGateCheck
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class ReadElementTest {

    @TempDir Path tempDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private long nextId = 1000;
    private long nextNode = 10;
    private Path root;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Database.setGateCheck(true);
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        root = tempDir.resolve("src");
        Files.createDirectories(root);
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'p', '" + root.toString().replace("'", "''") + "')");
            }
        });
        // Java: javadoc on lines 2-4, method 5-7
        write("A.java", "class A {", "/**", " * Doc of foo.", " */", "int foo() {", "  return 1;", "}", "int bar() { return 2; }", "}");
        long a = file("p/A.java");
        el(a, "mth", "A.foo()", 5, 7, 2);
        el(a, "mth", "A.bar()", 8, 8, null);
        // Python: docstring inside the body, doc_start_line after start_line
        write("m.py", "def f(x):", "    \"\"\"Doc.\"\"\"", "    return x", "", "def g():", "    pass");
        long m = file("p/m.py");
        el(m, "fn", "f(x)", 1, 3, 2);
        el(m, "fn", "g()", 5, 6, null);
        // Go
        write("u.go", "package u", "", "// Run runs.", "func (s *S) Run() {", "}");
        el(file("p/u.go"), "mth", "u.S.Run()", 4, 5, 3);
        // Rust
        write("r.rs", "/// Makes one.", "/// Second doc line.", "pub fn make() {", "}");
        el(file("p/r.rs"), "fn", "crate::make()", 3, 4, 1);
        // TypeScript
        write("t.ts", "/** Adds. */", "export function add(a: number) {", "  return a;", "}");
        el(file("p/t.ts"), "fn", "add(number)", 2, 4, 1);
        // Ambiguous in two files
        write("B.java", "class B {", "int foo() { return 3; }", "}");
        el(file("p/B.java"), "mth", "B.foo()", 2, 2, null);
        // Long class
        List<String> big = new ArrayList<>();
        for (int i = 1; i <= 300; i++) big.add("line " + i);
        write("Big.java", big.toArray(new String[0]));
        el(file("p/Big.java"), "cls", "Big", 1, 300, null);
        // Row without a file on disk
        el(file("p/Gone.java"), "cls", "Gone", 1, 5, null);
    }

    @AfterEach
    void tearDown() {
        Database.setGateCheck(false);
        if (Database.isInitialized()) Database.close();
    }

    private void write(String name, String... lines) throws Exception {
        Files.write(root.resolve(name), List.of(lines));
    }

    private long file(String path) throws Exception {
        long id = nextNode++;
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (" + id + ", 1, 1, 2, '" + path + "')");
            }
        });
        return id;
    }

    private void el(long file, String kind, String qn, int start, int end, Integer docStart) throws Exception {
        long id = nextId++;
        Database.writeChunk(() -> {
            try (PreparedStatement ps = Database.getConnection().prepareStatement(
                    "INSERT INTO elements (id, file_id, kind, qualified_name, start_line, end_line, doc_start_line) VALUES (?,?,?,?,?,?,?)")) {
                ps.setLong(1, id);
                ps.setLong(2, file);
                ps.setString(3, kind);
                ps.setString(4, qn);
                ps.setInt(5, start);
                ps.setInt(6, end);
                if (docStart == null) ps.setNull(7, java.sql.Types.INTEGER); else ps.setInt(7, docStart);
                ps.executeUpdate();
            }
        });
    }

    private long fileId(String path) throws Exception {
        return Database.read(() -> new Nodes(Database.getConnection()).findByPath(path).id());
    }

    /** Output without the {@code uid:} line (ticket 3030; its own tests read {@link #runRaw}), so the body tests stay readable. */
    private String run(String... args) {
        return runRaw(args).replaceFirst("(?m)^uid: F-\\S+\\n", "");
    }

    private String runRaw(String... args) {
        baos.reset();
        String[] full = new String[args.length + 1];
        full[0] = "read_element";
        System.arraycopy(args, 0, full, 1, args.length);
        cli.initializeArgs(full);
        cli.runNonInteractive();
        return baos.toString();
    }

    @Test
    void javaMethodWithJavadoc_docIncluded() {
        String out = run("A.foo");
        assertEquals("p/A.java:2-7 mth A.foo()\n2: /**\n3:  * Doc of foo.\n4:  */\n5: int foo() {\n6:   return 1;\n7: }", out.strip(), out);
    }

    @Test
    void printLineNumbersFalse_printsRawLines() {
        String out = run("A.foo", "--print_line_numbers", "false");
        assertEquals("p/A.java:2-7 mth A.foo()\n/**\n * Doc of foo.\n */\nint foo() {\n  return 1;\n}", out.strip(), out);
    }

    @Test
    void uidLineFollowsHeaderAndIsTheFindFilesUid() throws Exception {
        String uid = Uid.format(Uid.Kind.FILE, fileId("p/A.java"));
        String out = runRaw("A.foo");
        assertTrue(out.startsWith("p/A.java:2-7 mth A.foo()\nuid: " + uid + "\n2: /**"), out);
    }

    @Test
    void ambiguousCandidatesAreGroupedUnderFileUids() throws Exception {
        String a = Uid.format(Uid.Kind.FILE, fileId("p/A.java"));
        String b = Uid.format(Uid.Kind.FILE, fileId("p/B.java"));
        String out = runRaw("foo");
        assertTrue(out.contains(a + "\np/A.java:2-7 mth A.foo()\n"), out);
        assertTrue(out.contains(b + "\np/B.java:2-2 mth B.foo()\n"), out);
    }

    @Test
    void javaMethodWithoutDoc() {
        String out = run("bar");
        assertEquals("p/A.java:8-8 mth A.bar()\n8: int bar() { return 2; }", out.strip(), out);
    }

    @Test
    void pythonDocstringNotDuplicatedOrCut() {
        String out = run("f");
        assertEquals("p/m.py:1-3 fn f(x)\n1: def f(x):\n2:     \"\"\"Doc.\"\"\"\n3:     return x", out.strip(), out);
    }

    @Test
    void goFunctionWithSlashDoc() {
        String out = run("S.Run");
        assertTrue(out.startsWith("p/u.go:3-5 mth u.S.Run()\n"), out);
        assertTrue(out.contains("3: // Run runs.\n4: func (s *S) Run() {\n5: }"), out);
    }

    @Test
    void rustFnWithTripleSlashDoc() {
        String out = run("make");
        assertTrue(out.startsWith("p/r.rs:1-4 fn crate::make()\n"), out);
        assertTrue(out.contains("1: /// Makes one.\n2: /// Second doc line.\n3: pub fn make() {"), out);
    }

    @Test
    void typeScriptWithJsDoc() {
        String out = run("add");
        assertTrue(out.startsWith("p/t.ts:1-4 fn add(number)\n"), out);
        assertTrue(out.contains("1: /** Adds. */\n2: export function add"), out);
    }

    @Test
    void ambiguousName_listsCandidates_noSource() {
        String out = run("foo");
        assertTrue(out.contains("p/A.java:2-7 mth A.foo()"), out);
        assertTrue(out.contains("p/B.java:2-2 mth B.foo()"), out);
        assertTrue(out.contains("(2 matches: repeat with path=... or a fuller name)"), out);
        assertFalse(out.contains("return"), out);
    }

    @Test
    void path_disambiguates() {
        String out = run("foo", "--path", "p/B.java");
        assertEquals("p/B.java:2-2 mth B.foo()\n2: int foo() { return 3; }", out.strip(), out);
    }

    @Test
    void maxLines_cutsWithFooter() {
        String out = run("Big", "--max_lines", "5");
        assertTrue(out.startsWith("p/Big.java:1-300 cls Big\n"), out);
        assertTrue(out.contains("5: line 5"), out);
        assertFalse(out.contains("6: line 6"), out);
        assertTrue(out.contains("(element has 300 lines; showing first 5; use read_outline(path) or read_file_lines(path, start_line=a, end_line=b))"), out);
    }

    @Test
    void defaultMaxLines_is150() {
        String out = run("Big");
        assertTrue(out.contains("150: line 150"), out);
        assertFalse(out.contains("151: line 151"), out);
        assertTrue(out.contains("showing first 150"), out);
    }

    @Test
    void unknownName() {
        String out = run("nothingHere");
        assertTrue(out.contains("no element named nothingHere"), out);
    }

    @Test
    void fileMissingOnDisk() {
        String out = run("Gone");
        assertTrue(out.contains("File not found on disk"), out);
    }

    @Test
    void blankName_andBadMaxLines() {
        assertTrue(run("  ").length() > 0);
        assertTrue(run("A.foo", "--max_lines", "0").contains("max_lines must be at least 1"));
    }
}
