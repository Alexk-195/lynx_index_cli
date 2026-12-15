// @file_purpose Unit tests for HitElements: innermost element per search-hit chunk, ns exclusion, overlap fallback, name truncation and the one-query-per-page guarantee (ticket 2560)
// @keywords HitElementsTest HitElements innermost fallback ns MAX_NAME_CHARS queriesRun prepareStatement Proxy EXPLAIN
import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import lynxindex.*;
import lynxindex.MeiliClient.SearchHit;
import lynxindex.parsing.Element;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class HitElementsTest {

    @TempDir java.nio.file.Path tempDir;
    private long projectId;
    private long rootId;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        Projects.Entry p = new Projects(Database.getConnection()).ensureWithRootNode("src", "/x", new Nodes(Database.getConnection()));
        projectId = p.id();
        rootId = p.rootNodeId();
    }

    @AfterEach
    void tearDown() {
        if (Database.isInitialized()) Database.close();
    }

    private long file(String path) throws Exception {
        return new Nodes(Database.getConnection())
            .addOrUpdate(projectId, rootId, Nodes.TYPE_FILE, path, 10L, 1L).entry().id();
    }

    private static Element el(String kind, String name, int start, int end, Integer parent) {
        return new Element(kind, name, null, start, end, null, null, null, parent);
    }

    private long chunk(long fileId, int start, int end) throws Exception {
        return new Chunks(Database.getConnection()).add(fileId, 0, 1, start, end, false).id();
    }

    private static SearchHit hit(long chunkId, String path, int start, int end) {
        return new SearchHit(chunkId, "src", path, start, end, "code", "s", "c");
    }

    private Map<Long, String> labels(List<SearchHit> hits) throws Exception {
        return HitElements.labels(Database.getConnection(), hits);
    }

    /** package p (1-1); class A (3-30); method m (5-10); method n (12-20); field f (22-22). */
    private long javaFile() throws Exception {
        long f = file("src/A.java");
        new Elements(Database.getConnection()).insertAll(f, List.of(
            el("ns", "p", 1, 1, null),
            el("cls", "p.A", 3, 30, null),
            el("mth", "p.A.m()", 5, 10, 1),
            el("mth", "p.A.n(int)", 12, 20, 1),
            el("fld", "p.A.f", 22, 22, 1)));
        return f;
    }

    @Test
    void chunkStartingInMethodShowsTheMethodNotTheClass() throws Exception {
        long f = javaFile();
        long c = chunk(f, 6, 25);
        assertEquals(Map.of(c, "mth p.A.m()"), labels(List.of(hit(c, "src/A.java", 6, 25))));
    }

    @Test
    void chunkStartingBetweenMembersShowsTheClass() throws Exception {
        long f = javaFile();
        long c = chunk(f, 11, 30);
        assertEquals("cls p.A", labels(List.of(hit(c, "src/A.java", 11, 30))).get(c));
    }

    @Test
    void chunkInClassBodyOnFieldLineShowsField() throws Exception {
        long f = javaFile();
        long c = chunk(f, 22, 30);
        assertEquals("fld p.A.f", labels(List.of(hit(c, "src/A.java", 22, 30))).get(c));
    }

    @Test
    void namespaceOnlyCoverageShowsNothing() throws Exception {
        long f = javaFile();
        long header = chunk(f, 1, 2);
        assertTrue(labels(List.of(hit(header, "src/A.java", 1, 2))).isEmpty(),
            "package/imports chunk: only the ns element covers it");
    }

    @Test
    void chunkStartingBeforeFirstElementFallsBackToLargestOverlap() throws Exception {
        long f = file("src/b.c");
        new Elements(Database.getConnection()).insertAll(f, List.of(
            el("fn", "small", 10, 11, null), el("fn", "big", 12, 40, null)));
        long c = chunk(f, 1, 30);
        assertEquals("fn big", labels(List.of(hit(c, "src/b.c", 1, 30))).get(c));
    }

    @Test
    void sameStartLineTieTakesTheSmallestRange() throws Exception {
        long f = file("src/t.c");
        new Elements(Database.getConnection()).insertAll(f, List.of(
            el("st", "outer", 5, 50, null), el("st", "inner", 5, 9, 0)));
        long c = chunk(f, 6, 20);
        assertEquals("st inner", labels(List.of(hit(c, "src/t.c", 6, 20))).get(c));
    }

    @Test
    void fileWithoutElementsHasNoEntry() throws Exception {
        long plain = file("src/notes.txt");
        long c = chunk(plain, 1, 5);
        assertTrue(labels(List.of(hit(c, "src/notes.txt", 1, 5))).isEmpty());
    }

    @Test
    void longQualifiedNameIsCutWithEllipsis() throws Exception {
        long f = file("src/big.c");
        String name = "x".repeat(5000);
        new Elements(Database.getConnection()).insertAll(f, List.of(el("fld", name, 1, 3, null)));
        long c = chunk(f, 1, 3);
        String label = labels(List.of(hit(c, "src/big.c", 1, 3))).get(c);
        assertEquals("fld " + "x".repeat(HitElements.MAX_NAME_CHARS) + "...", label);
    }

    @Test
    void nameExactlyAtCapIsNotCut() {
        String name = "y".repeat(HitElements.MAX_NAME_CHARS);
        assertEquals("mth " + name, HitElements.label("mth", name));
    }

    /** Counts statements prepared or created on the connection. */
    private static Connection counting(Connection real, AtomicInteger statements) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
            (proxy, m, args) -> {
                if (m.getName().equals("prepareStatement") || m.getName().equals("createStatement")
                        || m.getName().equals("prepareCall")) {
                    statements.incrementAndGet();
                }
                try {
                    return m.invoke(real, args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            });
    }

    @Test
    void oneStatementForAWholePageOfHitsAcrossFiles() throws Exception {
        List<SearchHit> page = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            long f = file("src/F" + i + ".java");
            new Elements(Database.getConnection()).insertAll(f, List.of(
                el("cls", "F" + i, 1, 30, null), el("mth", "F" + i + ".m()", 5, 10, 0)));
            long c = chunk(f, 6, 12);
            page.add(hit(c, "src/F" + i + ".java", 6, 12));
        }
        AtomicInteger n = new AtomicInteger();
        Map<Long, String> out = HitElements.labels(counting(Database.getConnection(), n), page);
        assertEquals(1, n.get(), "exactly one statement for the page");
        assertEquals(40, out.size());
        assertEquals("mth F7.m()", out.get(page.get(7).id()));
    }

    @Test
    void emptyPageRunsNoStatement() throws Exception {
        AtomicInteger n = new AtomicInteger();
        assertTrue(HitElements.labels(counting(Database.getConnection(), n), List.of()).isEmpty());
        assertEquals(0, n.get());
    }

    @Test
    void queryUsesTheFileIdIndexNotATableScan() throws Exception {
        long f = javaFile();
        long c = chunk(f, 6, 25);
        try (var st = Database.getConnection().createStatement();
             var rs = st.executeQuery("EXPLAIN QUERY PLAN " + HitElements.sqlFor(1))) {
            StringBuilder plan = new StringBuilder();
            while (rs.next()) plan.append(rs.getString("detail")).append('\n');
            assertFalse(plan.toString().contains("SCAN e") || plan.toString().contains("SCAN elements"), plan.toString());
            assertTrue(plan.toString().contains("INDEX"), plan.toString());
        }
    }
}
