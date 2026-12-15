// @file_purpose Tests for the outline tool (ticket 2442): tree per language, Go/Rust re-nesting, anonymous and nested functions, depth, kind, doc, limit footer, errors, query plan
// @keywords OutlineTest outline ElementQueries tree depth kind doc limit parent_id re-nest Go Rust Python TypeScript C++ Java anonymous setGateCheck
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

public class OutlineTest {

    @TempDir Path tempDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private long nextId = 1000;
    private long nextNode = 10;
    private long dirId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Database.setGateCheck(true);
        baos = new ByteArrayOutputStream();
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(new ConsoleOutput(new PrintStream(baos), false));
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO projects (id, name, path) VALUES (1, 'p', '/x/p')");
                st.execute("INSERT INTO parsers (id, name) VALUES (1, 'java@1')");
            }
        });
        // Java: package, nested method-local anonymous class, documented field
        long j = node("p/A.java", 1);
        long ns = el(j, null, "ns", "p", 1, 1, null);
        long cls = el(j, ns, "cls", "p.Outer", 3, 60, "Outer class.\n\nSecond paragraph.");
        el(j, cls, "fld", "p.Outer.X", 5, 5, "A very long first line of documentation that goes on and on and on past eighty characters wide");
        long run = el(j, cls, "mth", "p.Outer.run()", 10, 30, null);
        el(j, run, "cls", "p.Outer$1", 15, 20, null);
        // Go: package is the parent of type and methods
        long g = node("p/ui.go", 1);
        long pkg = el(g, null, "ns", "model", 1, 1, null);
        el(g, pkg, "st", "model.UI", 10, 30, null);
        el(g, pkg, "mth", "model.UI.run()", 40, 45, null);
        el(g, pkg, "mth", "model.UI.Deep.inner()", 50, 52, null);
        el(g, pkg, "fn", "model.helper(int)", 60, 61, null);
        // Rust: impl methods are roots
        long r = node("p/ext.rs", 1);
        long envs = el(r, null, "st", "crate::Envs", 100, 110, null);
        el(r, envs, "fld", "crate::Envs::map", 101, 101, null);
        el(r, null, "mth", "crate::Envs::new(HashMap<String, String>)", 142, 155, null);
        // Python: nested function under its function
        long py = node("p/pool.py", 1);
        long pc = el(py, null, "cls", "Pool", 1, 50, null);
        long pm = el(py, pc, "mth", "Pool.run(x)", 5, 30, null);
        el(py, pm, "fn", "Pool.run.inner(y)", 8, 12, null);
        // TypeScript: class and namespace with the same name are two lines
        long ts = node("p/decision.ts", 1);
        el(ts, null, "cls", "DecisionModel", 198, 224, null);
        el(ts, null, "ns", "DecisionModel", 226, 241, null);
        // C++: namespace with an out-of-line member whose parent is the namespace
        long cc = node("p/d.cc", 1);
        long cns = el(cc, null, "ns", "ns", 1, 100, null);
        el(cc, cns, "cls", "ns::Matcher", 10, 20, null);
        el(cc, cns, "mth", "ns::Matcher::operator()(int)", 50, 52, null);
        el(cc, cns, "mth", "ns::Other::free()", 60, 61, null);
        el(cc, cns, "fn", "ns::" + "L".repeat(300), 70, 71, null);
        // no elements: one with a parse error, one never parsed, one directory
        long bad = node("p/bad.java", 1);
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO parsed_files (file_id, parser_id, error) VALUES (" + bad + ", 1, 'boom at 3:4')");
            }
        });
        node("p/plain.txt", 1);
        dirId = node("p/dir", 2);
        // many elements for the limit footer
        long big = node("p/Big.java", 1);
        long bc = el(big, null, "cls", "Big", 1, 500, null);
        for (int i = 0; i < 7; i++) el(big, bc, "mth", "Big.m" + i + "()", 10 + i * 10, 15 + i * 10, null);
    }

    @AfterEach
    void tearDown() {
        Database.setGateCheck(false);
        if (Database.isInitialized()) Database.close();
    }

    private long node(String path, int type) throws Exception {
        long id = nextNode++;
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (" + id + ", 1, " + type + ", 2, '" + path + "')");
            }
        });
        return id;
    }

    private long el(long file, Long parent, String kind, String qn, int start, int end, String doc) throws Exception {
        long id = nextId++;
        Database.writeChunk(() -> {
            try (PreparedStatement ps = Database.getConnection().prepareStatement(
                    "INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, start_line, end_line, doc_text, doc_start_line)"
                    + " VALUES (?,?,?,?,?,?,?,?,?)")) {
                ps.setLong(1, id);
                ps.setLong(2, file);
                if (parent == null) ps.setNull(3, java.sql.Types.INTEGER); else ps.setLong(3, parent);
                ps.setString(4, kind);
                ps.setString(5, qn);
                ps.setInt(6, start);
                ps.setInt(7, end);
                if (doc == null) { ps.setNull(8, java.sql.Types.VARCHAR); ps.setNull(9, java.sql.Types.INTEGER); }
                else { ps.setString(8, doc); ps.setInt(9, Math.max(1, start - 2)); }
                ps.executeUpdate();
            }
        });
        return id;
    }

    private long fileId(String path) throws Exception {
        return Database.read(() -> new Nodes(Database.getConnection()).findByPath(path).id());
    }

    /** Output without the {@code path:}/{@code uid:} header (ticket 3030; its own test reads {@link #outlineRaw}). */
    private String outline(String... args) {
        return outlineRaw(args).replaceFirst("^path: [^\\n]*\\nuid: F-[^\\n]*\\n", "");
    }

    private String outlineRaw(String... args) {
        baos.reset();
        String[] full = new String[args.length + 1];
        full[0] = "read_outline";
        System.arraycopy(args, 0, full, 1, args.length);
        cli.initializeArgs(full);
        cli.runNonInteractive();
        return baos.toString().strip().replace("\r", "");
    }

    @Test
    void java_nestedAndAnonymousClasses() {
        assertEquals("""
            ns   p  1-1
              cls  Outer  3-60
                fld  X  5-5
                mth  run()  10-30
                  cls  Outer$1  15-20""", outline("p/A.java"));
    }

    @Test
    void go_methodsRenestedUnderStruct() {
        assertEquals("""
            ns   model  1-1
              st   UI  10-30
                mth  run()  40-45
              mth  UI.Deep.inner()  50-52
              fn   helper(int)  60-61""", outline("p/ui.go"));
    }

    @Test
    void rust_implMethodsRenestedUnderStruct() {
        assertEquals("""
            st   crate::Envs  100-110
              fld  map  101-101
              mth  new(HashMap<String, String>)  142-155""", outline("p/ext.rs"));
    }

    @Test
    void python_nestedFunctionUnderEnclosingFunction() {
        assertEquals("""
            cls  Pool  1-50
              mth  run(x)  5-30
                fn   inner(y)  8-12""", outline("p/pool.py"));
    }

    @Test
    void typescript_namespaceAndClassWithSameNameAreTwoLines() {
        assertEquals("""
            cls  DecisionModel  198-224
            ns   DecisionModel  226-241""", outline("p/decision.ts"));
    }

    @Test
    void cpp_namespaceMembersAndOutOfLineMember() {
        String out = outline("p/d.cc");
        assertTrue(out.startsWith("""
            ns   ns  1-100
              cls  Matcher  10-20
                mth  operator()(int)  50-52
              mth  Other::free()  60-61
              fn   L"""), out);
        String last = out.lines().reduce((a, b) -> b).orElseThrow();
        assertTrue(last.contains("..."), last);
        assertTrue(last.indexOf("...") <= "  fn   ".length() + 120, "name cut at 120: " + last);
    }

    @Test
    void fileHeaderHasPathAndFindFilesUid_alsoWithoutElements() throws Exception {
        String uid = Uid.format(Uid.Kind.FILE, fileId("p/A.java"));
        String out = outlineRaw("p/A.java");
        assertTrue(out.startsWith("path: p/A.java\nuid: " + uid + "\n"), out);
        assertEquals(out, outlineRaw("--uid", uid), "path and uid give the same text");
        assertTrue(outlineRaw("p/plain.txt").startsWith("path: p/plain.txt\nuid: F-"), "header also before the no-elements text");
    }

    @Test
    void fileWithoutElements_saysSoAndShowsParseError() {
        String bad = outline("p/bad.java");
        assertTrue(bad.startsWith("no elements in p/bad.java"), bad);
        assertTrue(bad.contains("boom at 3:4"), bad);
        String plain = outline("p/plain.txt");
        assertTrue(plain.startsWith("no elements in p/plain.txt"), plain);
        assertFalse(plain.contains("parse error"), plain);
    }

    @Test
    void unknownPathAndDirectory_sameErrorAsReadFileLines() {
        assertTrue(outline("p/nope.java").contains("Unknown or not-indexed path: p/nope.java"));
    }

    @Test
    void folder_showsListingWithHint_andSkippedFileSaysNotIndexed() throws Exception {
        long dir = dirId;
        long child = nextNode++;
        long skipped = nextNode++;
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path) VALUES (" + child + ", 1, " + dir + ", 1, 2, 'p/dir/c.java')");
                st.execute("INSERT INTO nodes (id, project_id, parent_id, type_id, state_id, path, skip_reason) VALUES (" + skipped + ", 1, " + dir + ", 1, 5, 'p/dir/s.bin', 'BINARY')");
            }
        });
        String uid = Uid.format(Uid.Kind.FILE, dir);
        String hint = "Hint: " + uid + " is a folder; showing its entries. Use read_outline(uid=...) with a file UID below, or list_folder(uid="
            + uid + ", depth=2).";
        String byPath = outline("p/dir");
        assertEquals(hint, byPath.lines().findFirst().orElse(""), byPath);
        assertTrue(byPath.contains("p/dir/c.java  [file]  " + Uid.format(Uid.Kind.FILE, child)), byPath);
        assertEquals(byPath, outline("--uid", uid));
        assertEquals("file not indexed: BINARY (p/dir/s.bin is known by name only; its content is not indexed or readable through this tool)",
            outline("p/dir/s.bin").replace("\u2717 ", ""));
    }

    @Test
    void depth_zeroShowsOnlyRoots_oneShowsChildren() {
        assertEquals("ns   p  1-1", outline("p/A.java", "--depth", "0"));
        assertEquals("""
            ns   p  1-1
              cls  Outer  3-60""", outline("p/A.java", "--depth", "1"));
        assertTrue(outline("p/A.java", "--depth", "-1").contains("depth must be"));
    }

    @Test
    void kind_hiddenParentReplacedByChildrenAtItsIndent() {
        assertEquals("""
            mth  p.Outer.run()  10-30""", outline("p/A.java", "--kind", "mth"));
        assertEquals("""
            fld  p.Outer.X  5-5
            mth  p.Outer.run()  10-30""", outline("p/A.java", "--kind", "fld,mth"));
        assertEquals("""
            cls  p.Outer  3-60
              cls  Outer$1  15-20""", outline("p/A.java", "--kind", "type"));
        assertTrue(outline("p/A.java", "--kind", "bogus").contains("Unknown kind"));
        assertTrue(outline("p/A.java", "--kind", "enm").startsWith("no elements of kind enm in p/A.java"));
    }

    @Test
    void doc_appendsFirstLineCutAtEighty() {
        String out = outline("p/A.java", "--doc", "true");
        assertTrue(out.contains("cls  Outer  3-60  -- Outer class."), out);
        String x = out.lines().filter(l -> l.contains("fld  X")).findFirst().orElseThrow();
        String doc = x.substring(x.indexOf("-- ") + 3);
        assertEquals(80, doc.length(), x);
        assertFalse(out.contains("Second paragraph"), out);
        assertFalse(out.lines().filter(l -> l.contains("run()")).findFirst().orElseThrow().contains("--"), out);
        assertFalse(outline("p/A.java").contains("--"), "doc is off by default");
    }

    @Test
    void limit_footerGivesTotalAndShown() {
        String out = outline("p/Big.java", "--limit", "3");
        assertEquals(4, out.lines().count(), out);
        assertTrue(out.endsWith("(8 elements; first 3 shown; use depth, kind or search_by_element)"), out);
        String all = outline("p/Big.java");
        assertEquals(8, all.lines().count(), all);
        assertFalse(all.contains("elements;"), all);
        assertTrue(outline("p/Big.java", "--limit", "0").contains("limit must be"));
        assertTrue(outline("p/Big.java", "--limit", "5000").endsWith("(requested limit capped to 1000)"));
    }

    @Test
    void shorten_rules() {
        assertEquals("Outer$1", ElementQueries.shorten("p.Outer$1", "p.Outer.run()"));
        assertEquals("inner(y)", ElementQueries.shorten("Pool.run.inner(y)", "Pool.run(x)"));
        assertEquals("new()", ElementQueries.shorten("crate::Envs::new()", "crate::Envs"));
        assertEquals("other.Name", ElementQueries.shorten("other.Name", "p.Outer"));
        assertEquals("a.B", ElementQueries.shorten("a.B", null));
    }

    @Test
    void plan_elementsReadUsesTheFileIndex_noScan() throws Exception {
        try (var conn = ReadOnlySql.openReadOnly(Database.getPath());
             PreparedStatement ps = conn.prepareStatement("EXPLAIN QUERY PLAN " + ElementQueries.OUTLINE_SQL)) {
            ps.setInt(1, 1);
            ps.setLong(2, 10);
            StringBuilder sb = new StringBuilder();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) sb.append(rs.getString("detail")).append('\n');
            }
            String p = sb.toString();
            assertTrue(p.contains("SEARCH") && p.contains("file_id=?"), p);
            assertFalse(p.contains("CORRELATED"), p);
        }
    }
}
