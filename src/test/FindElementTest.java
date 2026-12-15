// @file_purpose Tests for the find_element tool (ticket 2441): name rules, kind words, source filter, members across files, FROM line, limit, query plans, MCP registration
// @keywords FindElementTest find_element ElementQueries qualified_name GLOB idx_elements_qname members Go Rust Python TypeScript C++ operator anonymous setGateCheck
import lynxindex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class FindElementTest {

    @TempDir Path tempDir;
    private ByteArrayOutputStream baos;
    private LynxIndexCLI cli;
    private long nextId = 1000;
    private long nextNode = 10;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Database.setGateCheck(true);
        baos = new ByteArrayOutputStream();
        ConsoleOutput console = new ConsoleOutput(new PrintStream(baos), false);
        cli = new LynxIndexCLI();
        cli.initialize();
        cli.setConsole(console);
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                int pid = 1;
                for (String s : new String[]{"lynx", "crush", "goose", "hermes", "web", "opencv"}) {
                    st.execute("INSERT INTO projects (id, name, path) VALUES (" + pid++ + ", '" + s + "', '/x/" + s + "')");
                }
            }
        });
        // Java
        long j = file(1, "lynx/lynxindex/HitElements.java");
        long cls = el(j, null, "cls", "lynxindex.HitElements", 10, 90, 8);
        el(j, cls, "mth", "lynxindex.HitElements.sqlFor(int)", 47, 63, 40);
        el(j, cls, "mth", "lynxindex.HitElements.sqlFor(String)", 70, 75, null);
        el(j, cls, "mth", "lynxindex.HitElements.label(String, String)", 80, 85, null);
        el(j, cls, "fld", "lynxindex.HitElements.MAX_NAME_CHARS", 12, 12, null);
        long j2 = file(1, "lynx/lynxindex/Other.java");
        el(j2, null, "mth", "lynxindex.Other.sqlFor(int)", 5, 9, null);
        el(j2, null, "ns", "lynxindex", 1, 1, null);
        // Go: methods are NOT children of the type, defined in another file
        long g1 = file(2, "crush/ui/model/ui.go");
        long ui = el(g1, null, "st", "model.UI", 10, 30, null);
        long g2 = file(2, "crush/ui/model/framecache.go");
        el(g2, null, "mth", "model.UI.markScrollOnly()", 163, 165, null);
        el(g2, null, "mth", "model.UI.invalidateFrames()", 169, 171, null);
        el(g2, null, "mth", "model.UI.Deep.inner()", 180, 182, null);
        long g3 = file(2, "crush/internal/log/http.go");
        el(g3, null, "mth", "log.HTTPRoundTripLogger.RoundTrip(*http.Request)", 28, 91, null);
        // Rust: '::' names, impl methods outside the struct
        long r1 = file(3, "goose/crates/ext.rs");
        long envs = el(r1, null, "st", "crate::Envs", 100, 110, null);
        el(r1, envs, "fld", "crate::Envs::map", 101, 101, null);
        el(r1, null, "mth", "crate::Envs::new(HashMap<String, String>)", 142, 155, 142 - 5);
        el(r1, null, "mth", "crate::Envs::get(&str)", 160, 170, null);
        long r2 = file(3, "goose/crates/more.rs");
        el(r2, null, "mth", "crate::Envs::extra()", 5, 6, null);
        // Python: docstring inside the body, doc_start_line after start_line
        long p1 = file(4, "hermes/agent/pool.py");
        long pc = el(p1, null, "cls", "CredentialPool", 1000, 1100, null);
        el(p1, pc, "mth", "CredentialPool.current()", 1047, 1049, 1048);
        // TypeScript: class + namespace merging
        long t1 = file(5, "web/decision.ts");
        el(t1, null, "cls", "DecisionModel", 198, 224, null);
        el(t1, null, "ns", "DecisionModel", 226, 241, null);
        el(t1, null, "mth", "QuickEntry.current()", 394, 395, null);
        // C++
        long c1 = file(6, "opencv/descriptor.cc");
        el(c1, null, "fn", "google::protobuf::(anonymous)::ToUpper(char)", 373, 375, null);
        el(c1, null, "mth", "ns::Matcher::operator()(int)", 400, 402, null);
        el(c1, null, "cls", "ns::MatchParser", 500, 600, null);
        el(c1, null, "cls", "ns::MatcherX", 610, 620, null);
        String longName = "ns::" + "L".repeat(300);
        el(c1, null, "fn", longName, 700, 701, null);
    }

    /** Ticket 2850: elements come from the real C++ parser, as the owner saw them in outline. */
    private void gtestFixture() throws Exception {
        String src = """
                #include <gtest/gtest.h>
                TEST(Widget_Clock, StartRun) {
                    int a = 1;
                }
                TEST(Widget_Clock, StopRun) {
                    int b = 2;
                }
                TEST_F(Fixture, Other) { }
                class Widget { public: void run(int); };
                """;
        List<lynxindex.parsing.Element> es = lynxindex.parsing.CppElementExtractor.extract(
                src.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        long f = file(6, "opencv/imx_test.cc");
        for (lynxindex.parsing.Element e : es) el(f, null, e.kind(), e.qualifiedName(), e.startLine(), e.endLine(), null);
    }

    @Test
    void macroElements_parserStoresMacroPlusArguments_andAreFoundByArguments() throws Exception {
        gtestFixture();
        assertTrue(find("TEST*").contains("TEST(Widget_Clock, StartRun)"));   // stored name, confirmed
        String a = find("*StartRun*", "--members", "true");
        assertTrue(a.contains("TEST(Widget_Clock, StartRun)"), a);
        assertFalse(a.contains("StopRun"), a);
        assertTrue(a.contains("matched in macro arguments"), a);
        assertTrue(a.contains("members apply to type-like matches only"), a);
        assertTrue(find("StartRun").contains("StartRun)"));
        assertTrue(find("Widget_Clock").contains("StopRun"));
        String sn = find("Widget_Clock.StopRun");
        assertTrue(sn.contains("StopRun") && !sn.contains("StartRun"), sn);
        assertTrue(find("Widget_Clock::StopRun").contains("StopRun"));
        assertTrue(find("Other").contains("TEST_F(Fixture, Other)"));
        String none = find("NoSuchThing");
        assertTrue(none.contains("matched by their arguments"), none);
    }

    @Test
    void normalMatch_doesNotUseArgumentFallback() throws Exception {
        gtestFixture();
        String out = find("Widget", "--members", "true");
        assertFalse(out.contains("macro arguments"), out);
        assertFalse(out.contains("members apply to type-like"), out);
    }

    private static String uid(long fileId) { return Uid.format(Uid.Kind.FILE, fileId); }

    /** Ticket 2990: the file UID is a header line before each file group; the match lines stay unchanged. */
    @Test
    void fileUidHeader_plainSearch_oneHeaderPerFile() {
        String out = find("sqlFor");
        String expected = uid(10) + "\n"
            + "lynx/lynxindex/HitElements.java:40-63 mth lynxindex.HitElements.sqlFor(int)\n"
            + "lynx/lynxindex/HitElements.java:70-75 mth lynxindex.HitElements.sqlFor(String)\n"
            + uid(11) + "\n"
            + "lynx/lynxindex/Other.java:5-9 mth lynxindex.Other.sqlFor(int)\n(3 matches)";
        assertEquals(expected, out.strip());
        assertEquals(2, out.lines().filter(l -> l.startsWith("F-")).count(), out);
        assertEquals(11, Uid.parse(Uid.Kind.FILE, uid(11)).id() );
    }

    @Test
    void fileUidHeader_wildcard() {
        String out = find("Mat*");
        assertTrue(out.startsWith(uid(19) + "\n"), out);
        assertEquals(1, out.lines().filter(l -> l.startsWith("F-")).count(), out);
        assertTrue(out.contains("opencv/descriptor.cc:500-600 cls ns::MatchParser"), out);
    }

    @Test
    void fileUidHeader_membersInOtherFileGetTheirOwnUid() {
        String out = find("model.UI", "--members", "true", "--source", "crush");
        String expected = uid(12) + "\n"
            + "crush/ui/model/ui.go:10-30 st model.UI\n"
            + "  " + uid(13) + "\n"
            + "  crush/ui/model/framecache.go:163-165 mth model.UI.markScrollOnly()\n"
            + "  crush/ui/model/framecache.go:169-171 mth model.UI.invalidateFrames()\n(1 match)";
        assertEquals(expected, out.strip());
        // members in the type's own file need no second header
        String rust = find("Envs", "--members", "true", "--source", "goose");
        assertTrue(rust.startsWith(uid(15) + "\n"), rust);
        assertTrue(rust.contains("  " + uid(16) + "\n  goose/crates/more.rs:5-6 mth crate::Envs::extra()"), rust);
        assertEquals(1, rust.lines().filter(l -> l.equals(uid(15))).count(), rust);
    }

    @Test
    void fileUidHeader_macroFallback() throws Exception {
        gtestFixture();
        long id = 20;                       // the file created last in gtestFixture
        String out = find("StartRun");
        assertTrue(out.startsWith(uid(id) + "\nopencv/imx_test.cc:"), out);
        assertTrue(out.contains("matched in macro arguments"), out);
    }

    @Test
    void membersWithoutTypeMatch_saysSo() {
        String out = find("sqlFor", "--members", "true");
        assertTrue(out.contains("members apply to type-like matches only"), out);
    }

    @Test
    void timeoutConfig_namesKey() {
        ReadOnlySql.configureElementTimeout(7);
        assertEquals(7000, ReadOnlySql.elementTimeoutMs());
        LynxIndexConfiguration bad = new LynxIndexConfiguration();
        bad.database_query_timeout_seconds = "junk";
        ReadOnlySql.configureElementTimeout(bad.get_database_query_timeout_seconds());
        assertEquals(ReadOnlySql.TIMEOUT_MS, ReadOnlySql.elementTimeoutMs());
        assertEquals("database.query_timeout_seconds", ReadOnlySql.ELEMENT_TIMEOUT_KEY);
    }

    @AfterEach
    void tearDown() {
        Database.setGateCheck(false);
        if (Database.isInitialized()) Database.close();
    }

    private long file(int project, String path) throws Exception {
        long id = nextNode++;
        Database.writeChunk(() -> {
            try (Statement st = Database.getConnection().createStatement()) {
                st.execute("INSERT INTO nodes (id, project_id, type_id, state_id, path) VALUES (" + id + ", " + project + ", 1, 2, '" + path + "')");
            }
        });
        return id;
    }

    private long el(long file, Long parent, String kind, String qn, int start, int end, Integer docStart) throws Exception {
        long id = nextId++;
        Database.writeChunk(() -> {
            try (PreparedStatement ps = Database.getConnection().prepareStatement(
                    "INSERT INTO elements (id, file_id, parent_id, kind, qualified_name, start_line, end_line, doc_start_line)"
                    + " VALUES (?,?,?,?,?,?,?,?)")) {
                ps.setLong(1, id);
                ps.setLong(2, file);
                if (parent == null) ps.setNull(3, java.sql.Types.INTEGER); else ps.setLong(3, parent);
                ps.setString(4, kind);
                ps.setString(5, qn);
                ps.setInt(6, start);
                ps.setInt(7, end);
                if (docStart == null) ps.setNull(8, java.sql.Types.INTEGER); else ps.setInt(8, docStart);
                ps.executeUpdate();
            }
        });
        return id;
    }
    private String find(String... args) {
        baos.reset();
        String[] full = new String[args.length + 1];
        full[0] = "search_by_element";
        System.arraycopy(args, 0, full, 1, args.length);
        cli.initializeArgs(full);
        cli.runNonInteractive();
        return baos.toString();
    }

    private static long count(String text, String needle) {
        return text.lines().filter(l -> l.contains(needle)).count();
    }

    @Test
    void simpleName_allOverloads_withDocInFrom() {
        String out = find("sqlFor", "--source", "lynx");
        assertTrue(out.contains("lynx/lynxindex/HitElements.java:40-63 mth lynxindex.HitElements.sqlFor(int)"), out);
        assertTrue(out.contains("lynx/lynxindex/HitElements.java:70-75 mth lynxindex.HitElements.sqlFor(String)"), out);
        assertTrue(out.contains("lynx/lynxindex/Other.java:5-9 mth lynxindex.Other.sqlFor(int)"), out);
        assertTrue(out.contains("(3 matches)"), out);
        // path order
        assertTrue(out.indexOf("HitElements.java") < out.indexOf("Other.java"), out);
    }

    @Test
    void partialAndFullQualifiedName_andSignature() {
        String partial = find("HitElements.sqlFor");
        assertEquals(2, count(partial, "HitElements.sqlFor"), partial);
        assertFalse(partial.contains("Other.java"), partial);
        String full = find("lynxindex.HitElements.sqlFor");
        assertEquals(2, count(full, "HitElements.sqlFor"), full);
        String sig = find("sqlFor(int)");
        assertEquals(2, count(sig, "sqlFor(int)"), sig);
        assertFalse(sig.contains("sqlFor(String)"), sig);
        String qsig = find("lynxindex.Other.sqlFor(int)");
        assertTrue(qsig.contains("Other.java:5-9") && qsig.contains("(1 match)"), qsig);
    }

    @Test
    void suffixRuleNeedsSeparatorBoundary() {
        String out = find("Elements.sqlFor");
        assertTrue(out.contains("no element named Elements.sqlFor"), out);
        assertTrue(out.contains("elements exist only for parsed files"), out);
        assertTrue(find("qlFor").contains("no element named"));
    }

    @Test
    void caseSensitive() {
        assertTrue(find("sqlfor").contains("no element named"));
    }

    @Test
    void colonColonAndDotAreEquivalent_rust() {
        String a = find("Envs::new");
        String b = find("Envs.new");
        assertTrue(a.contains("goose/crates/ext.rs:137-155 mth crate::Envs::new(HashMap<String, String>)"), a);
        assertEquals(a, b);
        String full = find("crate.Envs.new");
        assertEquals(a, full);
        String sig = find("Envs::get(&str)");
        assertTrue(sig.contains("crate::Envs::get(&str)"), sig);
    }

    @Test
    void wildcard() {
        String out = find("Mat*", "--kind", "type");
        assertTrue(out.contains("ns::MatchParser") && out.contains("ns::MatcherX"), out);
        String suffix = find("*Parser");
        assertTrue(suffix.contains("ns::MatchParser") && !suffix.contains("MatcherX"), suffix);
        assertTrue(find("Hit*.sql*").contains("(2 matches)"));
    }

    @Test
    void kindWordsAndCodes() {
        String callable = find("current", "--kind", "callable");
        assertTrue(callable.contains("CredentialPool.current()") && callable.contains("QuickEntry.current()"), callable);
        String codes = find("current", "--kind", "mth,fn");
        assertEquals(callable, codes);
        String field = find("MAX_NAME_CHARS", "--kind", "field");
        assertTrue(field.contains(" fld "), field);
        assertTrue(find("MAX_NAME_CHARS", "--kind", "callable").contains("no element named"));
        String bad = find("x", "--kind", "bogus");
        assertTrue(bad.contains("Unknown kind: bogus"), bad);
    }

    @Test
    void namespaceOnlyWithKindNs() {
        String def = find("DecisionModel", "--source", "web");
        assertTrue(def.contains("cls DecisionModel") && !def.contains(" ns "), def);
        String ns = find("DecisionModel", "--kind", "ns");
        assertTrue(ns.contains("ns DecisionModel") && !ns.contains("cls"), ns);
    }

    @Test
    void sourceFilter_stringListJsonAndUnknown() {
        assertEquals(1, count(find("sqlFor", "--source", "lynx"), "Other.java"));
        String none = find("current", "--source", "web", "--kind", "callable");
        assertTrue(none.contains("QuickEntry.current()") && !none.contains("CredentialPool"), none);
        String both = find("current", "--source", "web,hermes", "--kind", "callable");
        assertTrue(both.contains("QuickEntry") && both.contains("CredentialPool"), both);
        assertTrue(find("current", "--source", "nope").contains("Unknown source: nope"));
    }

    @Test
    void pythonDocstringElementIsNotCut() {
        String out = find("CredentialPool.current");
        // doc_start_line (1048) lies after start_line (1047): FROM stays the start line
        assertTrue(out.contains("hermes/agent/pool.py:1047-1049 mth CredentialPool.current()"), out);
    }

    @Test
    void membersFindGoMethodsInOtherFiles() {
        String out = find("model.UI", "--members", "true", "--source", "crush");
        assertTrue(out.contains("crush/ui/model/ui.go:10-30 st model.UI"), out);
        assertTrue(out.contains("  crush/ui/model/framecache.go:163-165 mth model.UI.markScrollOnly()"), out);
        assertTrue(out.contains("  crush/ui/model/framecache.go:169-171 mth model.UI.invalidateFrames()"), out);
        assertFalse(out.contains("Deep.inner"), "one level only: " + out);
    }

    @Test
    void membersUnionOfParentIdAndNamePrefix_rust() {
        String out = find("Envs", "--members", "true", "--source", "goose");
        assertTrue(out.contains("  goose/crates/ext.rs:101-101 fld crate::Envs::map"), out);      // parent_id
        assertTrue(out.contains("crate::Envs::new("), out);                                         // prefix
        assertTrue(out.contains("crate::Envs::get(&str)"), out);
        assertTrue(out.contains("  goose/crates/more.rs:5-6 mth crate::Envs::extra()"), out);      // other file
        assertEquals(1, count(out, "crate::Envs::map"), "no duplicate from the UNION: " + out);
    }

    @Test
    void membersOnlyForTypeLikeMatches_noMembersNote() {
        String out = find("ToUpper", "--members", "true");
        assertFalse(out.contains("  "), "functions get no member block: " + out);
        String cls = find("ns::MatchParser", "--members", "true");
        assertTrue(cls.contains("(no members)"), cls);
    }

    @Test
    void anonymousAndOperatorNames() {
        String anon = find("ToUpper");
        assertTrue(anon.contains("opencv/descriptor.cc:373-375 fn google::protobuf::(anonymous)::ToUpper(char)"), anon);
        assertTrue(find("(anonymous)::ToUpper").contains("ToUpper(char)"));
        assertTrue(find("Matcher.operator()").contains("ns::Matcher::operator()(int)"));
        assertTrue(find("operator()").contains("ns::Matcher::operator()(int)"));
        assertTrue(find("ns::Matcher::operator()(int)").contains("operator()(int)"));
    }

    @Test
    void noMatchAndLimitHit() {
        String none = find("NoSuchThing");
        assertTrue(none.strip().startsWith("no element named NoSuchThing (elements exist only for parsed files; try search_regex or search;"), none);
        String lim = find("sqlFor", "--limit", "2");
        assertEquals(2, count(lim, "sqlFor("), lim);
        assertTrue(lim.contains("(2 matches; limit 2 hit, narrow with kind or source)"), lim);
        assertTrue(find("sqlFor", "--limit", "0").contains("limit must be at least 1"));
        assertTrue(find("sqlFor", "--limit", "999").contains("(3 matches; requested limit capped to 200)") ||
                   find("sqlFor", "--limit", "999").contains("requested limit capped to 200"));
    }

    @Test
    void longNameCutAt120() {
        String out = find("L" .repeat(300));
        String line = out.lines().filter(l -> l.contains("fn ns::LLL")).findFirst().orElseThrow();
        assertTrue(line.endsWith("..."), line);
        assertEquals("opencv/descriptor.cc:700-701 fn ".length() + 120 + 3, line.length(), line);
    }

    @Test
    void blankNameIsAnError() {
        assertTrue(find(" ").toLowerCase().contains("name"));
    }

    // ---- plans -----------------------------------------------------------

    private String plan(ElementQueries.Query q) throws Exception {
        try (Connection conn = ReadOnlySql.openReadOnly(Database.getPath());
             PreparedStatement ps = conn.prepareStatement("EXPLAIN QUERY PLAN " + q.sql())) {
            for (int i = 0; i < q.params().size(); i++) {
                Object v = q.params().get(i);
                if (v instanceof Integer n) ps.setInt(i + 1, n); else ps.setString(i + 1, (String) v);
            }
            StringBuilder sb = new StringBuilder();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) sb.append(rs.getString("detail")).append('\n');
            }
            return sb.toString();
        }
    }

    @Test
    void plan_exactFullNameUsesQnameIndex() throws Exception {
        String p = plan(ElementQueries.exactQuery("lynxindex.HitElements.sqlFor", null, null, 20));
        assertTrue(p.contains("idx_elements_qname"), p);
        assertFalse(p.contains("SCAN e") || p.contains("SCAN elements"), p);
        assertNull(ElementQueries.exactQuery("sqlFor", null, null, 20), "a simple name has no exact path");
        assertNull(ElementQueries.exactQuery("Hit*", null, null, 20));
    }

    @Test
    void plan_wildcardScanIsOneCoveringScan_sourceNarrowsIt() throws Exception {
        String p = plan(ElementQueries.scanQuery("*Elements.sqlFor", null, null, 20));
        assertTrue(p.contains("sqlite_autoindex_elements_1"), p);
        assertEquals(1, count(p, "SCAN elements") + count(p, "SCAN e "), "single scan of elements: " + p);
        assertFalse(p.contains("CORRELATED"), p);
        // with source the scan covers only that source's files (file_id prefix of the unique index)
        String ps = plan(ElementQueries.scanQuery("*Elements.sqlFor", null, List.of("lynx"), 20));
        assertTrue(ps.contains("SEARCH elements USING COVERING INDEX sqlite_autoindex_elements_1 (file_id=?)"), ps);
        assertEquals(0, count(ps, "SCAN elements"), ps);
        assertTrue(find("*Elements.sqlFor", "--source", "lynx").contains("(2 matches)"));
    }

    /** Ticket 2860: a name without * before its signature is an index lookup on simple_name, never a scan. */
    @Test
    void plan_plainAndPartialNamesUseSimpleNameIndex() throws Exception {
        for (String n : new String[]{"sqlFor", "HitElements.sqlFor", "Envs::new", "sqlFor(int)", "operator()", "(anonymous)::ToUpper"}) {
            String p = plan(ElementQueries.scanQuery(n, null, null, 20));
            assertTrue(p.contains("idx_elements_simple (simple_name=?)"), n + ": " + p);
            assertFalse(p.contains("SCAN elements"), n + ": " + p);
        }
        String args = plan(ElementQueries.argsQuery("NoSuchThing", null, null, 20));
        assertTrue(args.contains("idx_elements_simple (simple_name>? AND simple_name<?)"), args);
        assertFalse(args.contains("SCAN elements"), args);
    }

    /** The generated column (schema.sql) and the Java form agree, also for the protected tokens. */
    @Test
    void simpleNameColumnMatchesJava() throws Exception {
        gtestFixture();
        long f = file(6, "opencv/extra.cc");
        el(f, null, "fn", "a.b(c.d)", 1, 1, null);
        el(f, null, "fn", "x::(anonymous)::y::operator()(int, std::vector<a::b>)", 2, 2, null);
        el(f, null, "fn", "(anonymous)", 3, 3, null);
        el(f, null, "fn", "ns::", 4, 4, null);
        el(f, null, "fn", "Größe::wert", 5, 5, null);
        el(f, null, "fn", "TEST(\n  Widget_Clock,\n  Multi)", 6, 6, null);
        int n = 0;
        try (Connection c = ReadOnlySql.openReadOnly(Database.getPath()); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT qualified_name, simple_name FROM elements")) {
            while (rs.next()) {
                assertEquals(ElementQueries.simpleName(rs.getString(1)), rs.getString(2), rs.getString(1));
                n++;
            }
        }
        assertTrue(n > 30, "rows checked: " + n);
        assertEquals("operator()", ElementQueries.simpleName("x::(anonymous)::y::operator()(int, std::vector<a::b>)"));
        assertEquals("TEST", ElementQueries.simpleName("TEST(Widget_Clock, StartRun)"));
        assertEquals("(anonymous)", ElementQueries.simpleName("ns::(anonymous)"));
        assertTrue(find("wert").contains("Größe::wert"));
    }

    /** Ticket 2860: the fallback searches macro-style elements only, not ordinary signatures. */
    @Test
    void argumentFallback_ignoresOrdinarySignatures() throws Exception {
        assertTrue(find("String").contains("no element named String"), find("String"));
        gtestFixture();
        assertTrue(find("Widget_Clock.StartRun").contains("matched in macro arguments"));
    }

    @Test
    void slowCallGetsFooterHint() throws Exception {
        try (Connection c = ReadOnlySql.openReadOnly(Database.getPath())) {
            String fast = ElementQueries.find(c, "sqlFor", null, null, false, null, 5_000);
            assertFalse(fast.contains("took"), fast);
            String slow = ElementQueries.find(c, "sqlFor", null, null, false, null, 5_000, 0);
            assertTrue(slow.matches("(?s).*matches; took \\d+\\.\\d s; to speed it up add source, or use a name without \\*\\)"), slow);
            String none = ElementQueries.find(c, "NoSuchThing", null, null, false, null, 5_000, 0);
            assertTrue(none.matches("(?s)no element named NoSuchThing .*\\n\\(took \\d+\\.\\d s; to speed it up add source, or use a name without \\*\\)"), none);
        }
    }

    /** Ticket 2860: one deadline bounds the whole call; an exhausted budget stops before the next statement. */
    @Test
    void timeoutBoundsWholeCall() throws Exception {
        try (Connection c = ReadOnlySql.openReadOnly(Database.getPath())) {
            java.sql.SQLException e = assertThrows(java.sql.SQLException.class,
                () -> ElementQueries.find(c, "sqlFor", null, null, false, null, 0));
            assertTrue(e.getMessage().contains("database.query_timeout_seconds"), e.getMessage());
        }
    }

    @Test
    void exactFullNameShortCircuitsToExactMatch() {
        // an exact full name returns exactly that element, not suffix matches elsewhere
        String out = find("lynxindex.Other.sqlFor");
        assertEquals(1, count(out, "sqlFor("), out);
    }
}
