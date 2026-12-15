// @file_purpose Tests of the TUI Sources view (ticket 1966): rows equal list_sources --detailed on a temp DB, counts equal listAllWithCounts, filter, Up/Down selection, Enter detail panel, actions prefilled into the Search prompt without running, loading off the render thread, 80x24 fit, headless ExternalTerminal run with F3
// @keywords SourcesViewTest SourcesView SourcesModel DbLoader list_sources --detailed listSourcesDetailedCells filter selection detail panel prefill refresh verify change_source loader thread blocking loader ExternalTerminal
import lynxindex.*;
import lynxindex.tui.*;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class SourcesViewTest {

    @TempDir
    Path tempDir;

    private LynxIndexCLI cli;
    private ConsoleOutput quiet;
    private TuiHarness h;

    @BeforeEach
    void setUp() throws Exception {
        Database.initialize(new LynxIndexConfiguration(), tempDir.resolve("test.db").toString());
        cli = new LynxIndexCLI();
        cli.initializeArgs(new String[0]);
        cli.initialize();
        cli.getConfig().meili_host = "http://127.0.0.1:1"; // unreachable: no Meili work
        quiet = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), false);
        cli.setConsole(quiet);
        cli.setStrictNonInteractive(true);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
        if (cli != null) cli.close();
        if (Database.isInitialized()) Database.close();
    }

    // ================================================================== helpers

    private void run(String line) {
        assertTrue(cli.dispatch(quiet, line), line);
    }

    private Path file(String name, String content) throws Exception {
        Path f = tempDir.resolve("src").resolve(name);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content);
        return f;
    }

    /** Three sources: alpha (1 file, auto-refresh row), beta (2 files, description), gamma (no size limit). */
    private void threeSources() throws Exception {
        run("index_file " + file("a.c", "int a;\n") + " --source alpha --push false");
        run("index_file " + file("b1.c", "int b1;\n") + " --source beta --push false");
        run("index_file " + file("b2.c", "int b2;\nint b3;\n") + " --source beta --push false");
        run("index_file " + file("g.c", "int g;\n") + " --source gamma --push false");
        run("change_source beta --description \"Beta code base\"");
        run("change_source gamma --max_file_kb 0");
        run("auto_refresh_add --source alpha --interval 60");
    }

    private SourcesView loaded(List<String> prefilled) {
        SourcesView v = new SourcesView(new SourcesModel.DbLoader(cli.getConfig()), prefilled::add);
        v.reload();
        TuiHarness.await(() -> !v.isLoading() && v.snapshot().phase() == SourcesModel.Phase.DONE, "load done");
        return v;
    }

    private static KeyEvent key(KeyAction a) {
        return new KeyEvent(a, "");
    }

    private static void type(View v, String text) {
        for (int i = 0; i < text.length(); i++) v.onKey(new KeyEvent(KeyAction.CHAR, String.valueOf(text.charAt(i))));
    }

    private static String plain(List<AttributedString> lines) {
        StringBuilder sb = new StringBuilder();
        for (AttributedString l : lines) sb.append(l.toString()).append('\n');
        return sb.toString();
    }

    /** The rows {@code list_sources --detailed} prints, captured from its table call. */
    private List<List<String>> listSourcesDetailedRows() {
        List<List<String>> rows = new ArrayList<>();
        ConsoleOutput capture = new ConsoleOutput(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), false) {
            @Override
            public void printTable(List<TableColumn> columns, List<TableRow> r, String summary) {
                for (TableRow row : r) rows.add(List.copyOf(row.getValues()));
            }
        };
        assertTrue(cli.dispatch(capture, "list_sources --detailed true"));
        return rows;
    }

    // ================================================================== data

    @Test
    void rowsEqualListSourcesDetailed_andCountsEqualStatusCounts() throws Exception {
        threeSources();
        SourcesView v = loaded(new ArrayList<>());
        List<List<String>> expected = listSourcesDetailedRows();
        List<List<String>> actual = new ArrayList<>();
        for (SourcesModel.Source s : v.snapshot().sources()) actual.add(SourcesModel.listSourcesDetailedCells(s));
        assertEquals(3, expected.size());
        assertEquals(expected, actual, "the view's rows are list_sources --detailed");
        assertEquals("none", actual.get(2).get(5), "gamma has no size limit");
        assertEquals("Beta code base", actual.get(1).get(1));

        List<Projects.SourceSummary> counts = Database.read(() -> new Projects(Database.getConnection()).listAllWithCounts());
        for (int i = 0; i < counts.size(); i++) {
            SourcesModel.Source s = v.snapshot().sources().get(i);
            assertEquals(counts.get(i).name(), s.name());
            assertEquals(counts.get(i).fileCount(), s.files(), "files of " + s.name());
            assertEquals(counts.get(i).chunkCount(), s.chunks(), "chunks of " + s.name());
        }
        assertEquals(2, v.snapshot().sources().get(1).files());
        assertEquals(1, v.snapshot().sources().get(0).schedules().size(), "alpha's auto-refresh row");
        assertNotNull(v.snapshot().meiliState());
        assertNotEquals("ok", v.snapshot().meiliState(), "Meilisearch is unreachable in this test");
        assertEquals(3, v.sourceCount());

        String screen = plain(v.render(120, 20));
        assertTrue(screen.contains("3 of 3 sources"), screen);
        for (String col : List.of("NAME", "FILES", "CHUNKS", "LAST REFRESH", "VERIFY", "DESCRIPTION")) {
            assertTrue(screen.contains(col), col + "\n" + screen);
        }
        assertTrue(screen.contains("Beta code base"), screen);
        assertTrue(screen.contains("? no meili"), screen);
        assertTrue(screen.contains("unreachable"), screen);
        String alphaRow = screen.lines().filter(l -> l.contains("alpha")).findFirst().orElseThrow();
        assertTrue(alphaRow.trim().startsWith("▸"), "first row selected: " + alphaRow);
    }

    @Test
    void emptyDatabase_saysHowToAddASource() {
        SourcesView v = loaded(new ArrayList<>());
        assertEquals(0, v.sourceCount());
        String screen = plain(v.render(100, 12));
        assertTrue(screen.contains("No sources indexed"), screen);
        assertNull(v.selected());
        v.onKey(key(KeyAction.ENTER));
        assertFalse(v.detailsOpen(), "nothing to open");
    }

    // ================================================================== keys

    @Test
    void filterSelectionDetailsAndPrefilledActions() throws Exception {
        threeSources();
        List<String> prefilled = new ArrayList<>();
        SourcesView v = loaded(prefilled);

        // filter
        type(v, "bet");
        assertEquals(List.of("beta"), v.visible().stream().map(SourcesModel.Source::name).toList());
        String screen = plain(v.render(120, 20));
        assertTrue(screen.contains("1 of 3 sources") && screen.contains("filter bet"), screen);
        assertFalse(screen.contains("alpha"), screen);
        type(v, "zzz");
        assertTrue(plain(v.render(120, 20)).contains("No source matches the filter"));
        for (int i = 0; i < 6; i++) v.onKey(key(KeyAction.BACKSPACE));
        assertEquals(3, v.visible().size());
        type(v, "code base"); // words of the description, ANDed
        assertEquals("beta", v.selected().name());
        for (int i = 0; i < 9; i++) v.onKey(key(KeyAction.BACKSPACE));

        // selection is kept by name, Up/Down move it
        assertEquals("beta", v.selected().name(), "the selection survives clearing the filter");
        v.onKey(key(KeyAction.DOWN));
        assertEquals("gamma", v.selected().name());
        v.onKey(key(KeyAction.DOWN));
        assertEquals("gamma", v.selected().name(), "stops at the end");
        v.onKey(key(KeyAction.UP));
        v.onKey(key(KeyAction.UP));
        v.onKey(key(KeyAction.UP));
        assertEquals("alpha", v.selected().name());

        // details of alpha
        v.onKey(key(KeyAction.ENTER));
        assertTrue(v.detailsOpen());
        screen = plain(v.render(120, 30));
        assertTrue(screen.contains("source alpha"), screen);
        assertTrue(screen.contains("root dir"), screen);
        assertTrue(screen.contains(tempDir.toString()), "the root dir is shown: " + screen);
        assertTrue(screen.contains("size limit 512 (default)"), screen);
        assertTrue(screen.contains("auto-refresh") && screen.contains("every 60s"), screen);
        assertTrue(screen.contains("[ refresh ]") && screen.contains("[ index_verify ]") && screen.contains("[ source_set ]"), screen);
        assertEquals("refresh --source alpha", v.actionLine());

        // Right picks verify, Enter prefills it; nothing runs
        v.onKey(key(KeyAction.RIGHT));
        assertEquals("index_verify --source alpha", v.actionLine());
        long before = cli.getEventBus().totalPublished();
        v.onKey(key(KeyAction.ENTER));
        assertEquals(List.of("index_verify --source alpha"), prefilled);
        assertFalse(v.detailsOpen(), "the panel closes after the action");
        assertEquals(before, cli.getEventBus().totalPublished(), "no request was submitted");

        // change_source leaves the cursor after the name; Esc closes the panel without action
        v.onKey(key(KeyAction.ENTER));
        v.onKey(key(KeyAction.LEFT));
        assertEquals("source_set alpha ", v.actionLine());
        v.onKey(key(KeyAction.ESC));
        assertFalse(v.detailsOpen());
        assertEquals(1, prefilled.size(), "Esc runs nothing");
        // typing in the filter while the panel is open keeps it on a visible row
        v.onKey(key(KeyAction.ENTER));
        type(v, "gam");
        assertFalse(v.detailsOpen(), "alpha is filtered out: the panel closes");
    }

    @Test
    void namesWithSpacesAreQuotedInActions() throws Exception {
        run("index_file " + file("s.c", "int s;\n") + " --source x --push false");
        run("change_source x --name \"my repo\"");
        List<String> prefilled = new ArrayList<>();
        SourcesView v = loaded(prefilled);
        assertEquals("my repo", v.selected().name());
        v.onKey(key(KeyAction.ENTER));
        assertEquals("refresh --source \"my repo\"", v.actionLine());
    }

    // ================================================================== loading

    @Test
    void loadingRunsOffTheRenderThread_andKeepsTheCachedRows() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        List<String> loaderThreads = new ArrayList<>();
        SourcesModel.Loader blocking = new SourcesModel.Loader() {
            @Override
            public List<SourcesModel.Source> sources() {
                synchronized (loaderThreads) { loaderThreads.add(Thread.currentThread().getName()); }
                return List.of(new SourcesModel.Source(1, "big", "ten million docs", "/data/big", null, true, null,
                    List.of(), -1, -1, null));
            }

            @Override
            public long[] counts(SourcesModel.Source s) throws Exception {
                release.await(10, TimeUnit.SECONDS); // a slow COUNT(*) on a huge DB
                return new long[] {10_000_000L, 12_345_678L};
            }

            @Override
            public SourcesModel.MeiliCounts meili() {
                return new SourcesModel.MeiliCounts(Map.of("big", 12_345_000L), "ok");
            }
        };
        SourcesView v = new SourcesView(blocking, null);
        long t0 = System.nanoTime();
        v.onActivate(); // view entered: starts a load
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 500, "onActivate does not wait for the load");
        TuiHarness.await(() -> v.snapshot().phase() == SourcesModel.Phase.COUNTING, "rows first");
        String screen = plain(v.render(100, 12));
        assertTrue(screen.contains("big") && screen.contains("counting files and chunks"), screen);
        assertTrue(screen.contains("…"), "counts pending: " + screen);
        v.onKey(key(KeyAction.CTRL_R)); // a reload during a load is queued, not started twice
        release.countDown();
        TuiHarness.await(() -> !v.isLoading() && v.snapshot().phase() == SourcesModel.Phase.DONE, "loaded");
        screen = plain(v.render(100, 12));
        assertTrue(screen.contains("12 345 678"), screen);
        assertTrue(screen.contains("✘ 678 missing"), "quick verify state: " + screen);
        synchronized (loaderThreads) {
            assertTrue(loaderThreads.size() >= 1 && loaderThreads.size() <= 2, loaderThreads.toString());
            for (String n : loaderThreads) assertEquals("tui-sources-loader", n);
        }
        // entering again right away uses the cache
        int loads;
        synchronized (loaderThreads) { loads = loaderThreads.size(); }
        v.onActivate();
        Thread.sleep(50);
        synchronized (loaderThreads) { assertEquals(loads, loaderThreads.size(), "fresh data is not reloaded"); }
    }

    @Test
    void fitsAt80x24_withDetailsOpen() throws Exception {
        threeSources();
        SourcesView v = loaded(new ArrayList<>());
        v.onKey(key(KeyAction.ENTER));
        List<AttributedString> lines = v.render(80, 19); // 24 rows minus bars and prompt
        assertEquals(19, lines.size());
        for (AttributedString l : lines) assertTrue(l.columnLength() <= 80, l.toString());
        String screen = plain(lines);
        assertTrue(screen.contains("NAME") && screen.contains("alpha"), "table kept above the panel: " + screen);
        assertTrue(screen.contains("[ refresh ]"), "action bar visible: " + screen);
        // very narrow: low-priority columns are dropped, the name stays
        String narrow = plain(v.render(40, 19));
        assertTrue(narrow.contains("NAME") && !narrow.contains("LAST REFRESH"), narrow);
    }

    // ================================================================== headless terminal

    @Test
    void headless_f3LoadsFiltersAndPrefillsTheSearchPrompt() throws Exception {
        threeSources();
        SearchView search = SearchView.create(cli, null);
        SourcesView sources = new SourcesView(new SourcesModel.DbLoader(cli.getConfig()), search::prefill);
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        o.views = Map.of(ViewId.SEARCH, search, ViewId.SOURCES, sources);
        h = new TuiHarness(120, 35, o);

        h.send("\033OR"); // F3
        h.awaitView(ViewId.SOURCES);
        h.awaitFrame(s -> s.contains("3 of 3 sources") && s.contains("Beta code base") && s.contains("? no meili"), "loaded");
        h.send("gam");
        h.awaitFrame(s -> s.contains("1 of 3 sources") && s.contains("> gam"), "filtered");
        h.send("\r"); // details
        h.awaitFrame(s -> s.contains("source gamma") && s.contains("size limit none"), "details");
        h.send("\r"); // first action: refresh, into the Search prompt
        h.awaitView(ViewId.SEARCH);
        String f = h.awaitFrame(s -> s.contains("> refresh --source gamma"), "prefilled prompt");
        assertTrue(search.activeRequests().isEmpty(), "nothing was run: " + f);
        h.send("\033[21~"); // F10
        h.confirmExit();
        h.awaitEnd();
    }
}
