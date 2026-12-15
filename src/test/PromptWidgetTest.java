// @file_purpose Tests of the TUI PromptWidget (ticket 1993): marker and placeholder, wide-character cursor column, horizontal scroll, multi-line paste marker, paste sanitising, Ctrl+R indicator, bracketed paste end-to-end on a headless ExternalTerminal
// @keywords PromptWidgetTest bracketed paste 2004 PASTE_BEGIN PASTE_END PasteReader.read sanitizePaste [+N lines] horizontal scroll wide CJK cursor column placeholder filter prompt reuse Sources view
import lynxindex.PromptInputHistory;
import lynxindex.tui.HistoryLineEditor;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyBindings;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import lynxindex.tui.PasteReader;
import lynxindex.tui.PlaceholderView;
import lynxindex.tui.PromptWidget;
import lynxindex.tui.TuiApp;
import lynxindex.tui.View;
import lynxindex.tui.ViewId;
import org.jline.keymap.KeyMap;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class PromptWidgetTest {

    private TuiHarness h;

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
    }

    // ================================================================== helpers

    private static PromptWidget commandWidget(List<String> submitted) {
        PromptWidget w = PromptWidget.withHistory(new HistoryLineEditor(new LineEditor(), new PromptInputHistory()))
            .placeholder("type a command");
        if (submitted != null) w.onSubmit(submitted::add);
        return w;
    }

    private static void type(PromptWidget w, String s) {
        s.codePoints().forEach(cp -> w.handle(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
    }

    private static void key(PromptWidget w, KeyAction a, int times) {
        for (int i = 0; i < times; i++) w.handle(KeyEvent.of(a));
    }

    /** The text drawn from the cursor column on (what the terminal shows under and right of the cursor). */
    private static String atCursor(View.PromptLine pl) {
        AttributedString l = pl.line();
        return l.columnSubSequence(pl.cursorColumn(), l.columnLength()).toString();
    }

    // ================================================================== rendering

    @Test
    void emptyLine_showsMarkerAndPlaceholder_cursorAfterMarker() {
        PromptWidget w = commandWidget(null);
        View.PromptLine pl = w.render(80);
        assertEquals("> type a command", pl.line().toString());
        assertEquals(2, pl.cursorColumn());
        type(w, "ab");
        pl = w.render(80);
        assertEquals("> ab", pl.line().toString());
        assertEquals(4, pl.cursorColumn());
        w.marker("filter: ");
        assertEquals(10, w.render(80).cursorColumn());
        assertTrue(w.render(5).line().columnLength() <= 5, "fits a tiny width");
    }

    @Test
    void wideAndCombiningCharacters_cursorInTerminalColumns() {
        PromptWidget w = commandWidget(null);
        type(w, "日本語x");
        View.PromptLine pl = w.render(80);
        assertEquals(2 + 7, pl.cursorColumn(), "3 wide characters = 6 columns, plus x");
        key(w, KeyAction.LEFT, 1);
        assertEquals(2 + 6, w.render(80).cursorColumn());
        key(w, KeyAction.LEFT, 1);
        pl = w.render(80);
        assertEquals(2 + 4, pl.cursorColumn());
        assertTrue(atCursor(pl).startsWith("語"), atCursor(pl));

        PromptWidget c = commandWidget(null);
        c.editor().set("éa"); // e + combining acute = one column
        assertEquals(2 + 2, c.render(80).cursorColumn());
        key(c, KeyAction.LEFT, 1);
        assertEquals(2 + 1, c.render(80).cursorColumn());
        key(c, KeyAction.LEFT, 1);
        assertEquals(2, c.render(80).cursorColumn(), "the combining mark moves with its base");

        PromptWidget e = commandWidget(null);
        e.editor().set("a😀b"); // emoji (surrogate pair, 2 columns)
        key(e, KeyAction.LEFT, 1);
        View.PromptLine ep = e.render(80);
        assertEquals(2 + 3, ep.cursorColumn());
        assertEquals("b", atCursor(ep));
    }

    @Test
    void longLine_scrollsHorizontally_cursorAlwaysVisible() {
        PromptWidget w = commandWidget(null);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 60; i++) sb.append((char) ('a' + i % 26));
        type(w, sb.toString());
        View.PromptLine pl = w.render(20);
        assertTrue(pl.line().columnLength() <= 20, pl.line().toString());
        assertTrue(pl.line().toString().startsWith("> «"), "hidden text on the left: " + pl.line());
        assertTrue(pl.line().toString().endsWith("defgh"), "the end of the text is shown: " + pl.line());
        assertEquals(pl.line().columnLength(), pl.cursorColumn(), "cursor right after the last character");
        assertTrue(pl.cursorColumn() < 20);

        key(w, KeyAction.HOME, 1);
        pl = w.render(20);
        assertEquals(2, pl.cursorColumn());
        assertTrue(pl.line().toString().startsWith("> abcdef"), pl.line().toString());
        assertTrue(pl.line().toString().endsWith("»"), "hidden text on the right: " + pl.line());

        // moving inside the window does not scroll
        key(w, KeyAction.RIGHT, 5);
        pl = w.render(20);
        assertTrue(pl.line().toString().startsWith("> abcdef"), pl.line().toString());
        assertEquals(7, pl.cursorColumn());

        // every cursor position: the character under the cursor is the one at the cursor
        key(w, KeyAction.HOME, 1);
        for (int i = 0; i < sb.length(); i++) {
            pl = w.render(20);
            assertTrue(pl.cursorColumn() >= 2 && pl.cursorColumn() < 20, "visible at " + i);
            assertEquals(sb.charAt(i), atCursor(pl).charAt(0), "pos " + i + " row " + pl.line());
            key(w, KeyAction.RIGHT, 1);
        }
    }

    @Test
    void longWideLine_scrolls_withCorrectCursorOnEveryPosition() {
        PromptWidget w = commandWidget(null);
        String s = "日本語のテキスト、長い行aこれは試験です漢字かな交じり文";
        w.editor().set(s);
        key(w, KeyAction.HOME, 1);
        int[] cps = s.codePoints().toArray();
        for (int i = 0; i < cps.length; i++) {
            View.PromptLine pl = w.render(21);
            assertTrue(pl.line().columnLength() <= 21, pl.line().toString());
            assertTrue(pl.cursorColumn() >= 2 && pl.cursorColumn() < 21, "visible at " + i + ": " + pl.cursorColumn());
            assertEquals(new String(Character.toChars(cps[i])), atCursor(pl).substring(0, Character.charCount(cps[i])),
                "pos " + i + " row " + pl.line());
            key(w, KeyAction.RIGHT, 1);
        }
        View.PromptLine end = w.render(21);
        assertTrue(end.cursorColumn() < 21);
        assertEquals("", atCursor(end).trim());
    }

    // ================================================================== paste

    @Test
    void multiLinePaste_isOneLineWithMarker_andDoesNotSubmit() {
        List<String> submitted = new ArrayList<>();
        PromptWidget w = commandWidget(submitted);
        type(w, "x ");
        LineEditor.Result r = w.handle(new KeyEvent(KeyAction.PASTE, "line1\r\nline2\rline3\n"));
        assertEquals(LineEditor.Result.CHANGED, r);
        assertTrue(submitted.isEmpty(), "a paste never submits");
        assertEquals("x line1\nline2\nline3", w.text());
        assertEquals(2, w.extraLines());
        View.PromptLine pl = w.render(60);
        String row = pl.line().toString();
        assertTrue(row.startsWith("> x line1↵line2↵line3"), row);
        assertTrue(row.endsWith("[+2 lines]"), row);
        assertEquals(60, pl.line().columnLength());
        assertEquals(2 + "x line1↵line2↵line3".length(), pl.cursorColumn());

        w.handle(KeyEvent.of(KeyAction.UNDO));
        assertEquals("x ", w.text(), "the whole paste is one undo step");
        w.handle(new KeyEvent(KeyAction.PASTE, "a\nb"));
        assertTrue(w.render(60).line().toString().endsWith("[+1 line]"));

        w.handle(KeyEvent.of(KeyAction.ENTER));
        assertEquals(List.of("x a\nb"), submitted, "Enter submits the whole text");
        assertEquals("", w.text());
        assertEquals("> type a command", w.render(60).line().toString());
    }

    @Test
    void sanitizePaste_normalisesLineBreaksAndDropsControls() {
        assertEquals("a\nb\nc", PromptWidget.sanitizePaste("a\r\nb\rc\r\n\n"));
        assertEquals("a\tb", PromptWidget.sanitizePaste("a\tb"));
        assertEquals("ab[31m", PromptWidget.sanitizePaste("a\033b\u0000\u007f[31m"));
        assertEquals("日本😀", PromptWidget.sanitizePaste("日本😀"));
        assertEquals("", PromptWidget.sanitizePaste("\n\n"));
        assertEquals("", PromptWidget.sanitizePaste(null));
        String big = "x".repeat(PromptWidget.MAX_PASTE_CHARS + 10);
        assertEquals(PromptWidget.MAX_PASTE_CHARS, PromptWidget.sanitizePaste(big).length());
    }

    @Test
    void tabInPaste_isDrawnAsOneColumn() {
        PromptWidget w = commandWidget(null);
        w.paste("a\tb");
        View.PromptLine pl = w.render(40);
        assertEquals("> a b", pl.line().toString());
        assertEquals(5, pl.cursorColumn());
    }

    @Test
    void readPaste_stopsAtEndMarker() {
        assertEquals("abc", PasteReader.read(source("abc\033[201~rest")));
        assertEquals("a\033[A b\033[20x", PasteReader.read(source("a\033[A b\033[20x\033[201~")), "escapes inside are kept");
        assertEquals("line1\r\nline2", PasteReader.read(source("line1\r\nline2\033[201~")));
        assertEquals("no end", PasteReader.read(source("no end")), "EOF ends the paste");
        assertEquals("日本😀", PasteReader.read(source("日本😀\033[201~")));
        String big = "y".repeat(PromptWidget.MAX_PASTE_CHARS + 100);
        java.util.function.IntSupplier src = source(big + "\033[201~after");
        assertEquals(PromptWidget.MAX_PASTE_CHARS, PasteReader.read(src).length(), "capped");
        assertEquals('a', src.getAsInt(), "the end marker is still found after the cap");
    }

    private static java.util.function.IntSupplier source(String s) {
        int[] cps = s.codePoints().toArray();
        int[] pos = {0};
        return () -> pos[0] < cps.length ? cps[pos[0]++] : -1;
    }

    @Test
    void keyMap_bindsPasteStart() {
        KeyMap<KeyAction> km = KeyBindings.defaults().buildKeyMap(null, 50);
        assertEquals(KeyAction.PASTE, km.getBound(KeyBindings.PASTE_BEGIN));
        assertEquals(KeyAction.MENU, km.getBound("\033[20~"), "F9 is not swallowed by the paste prefix");
        assertEquals(KeyAction.EXIT, km.getBound("\033[21~"));
    }

    // ================================================================== history search, filter

    @Test
    void ctrlR_showsIndicatorWithCursor_pasteAcceptsTheMatch() {
        PromptInputHistory hist = new PromptInputHistory();
        hist.add("search kmalloc");
        hist.add("status");
        PromptWidget w = PromptWidget.withHistory(new HistoryLineEditor(new LineEditor(), hist));
        w.handle(KeyEvent.of(KeyAction.CTRL_R));
        type(w, "km");
        View.PromptLine pl = w.render(80);
        assertTrue(pl.line().toString().startsWith("(reverse-i-search)`km': search kmalloc"), pl.line().toString());
        assertEquals(w.history().indicatorCursorColumn(), pl.cursorColumn());
        w.handle(new KeyEvent(KeyAction.PASTE, " x"));
        assertFalse(w.history().isSearching());
        assertEquals("search kmalloc x", w.text());
    }

    @Test
    void filterPrompt_reportsChanges_leavesEnterToTheOwner() {
        List<String> changes = new ArrayList<>();
        PromptWidget f = PromptWidget.filter(new LineEditor()).placeholder("type to filter").onChange(changes::add);
        assertEquals("> type to filter", f.render(40).line().toString());
        type(f, "ab");
        key(f, KeyAction.LEFT, 1);
        f.handle(new KeyEvent(KeyAction.PASTE, "X"));
        assertEquals(List.of("a", "ab", "aXb"), changes, "one call per change, none for a cursor move");
        assertEquals(LineEditor.Result.NOT_HANDLED, f.handle(KeyEvent.of(KeyAction.ENTER)));
        assertEquals(LineEditor.Result.NOT_HANDLED, f.handle(KeyEvent.of(KeyAction.UP)), "no history");
        f.clear();
        assertEquals(List.of("a", "ab", "aXb", ""), changes);
    }

    // ================================================================== headless terminal

    @Test
    void headless_bracketedPaste_wideChars_andFilterPromptInASecondView() throws Exception {
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        h = new TuiHarness(80, 24, o);
        TuiHarness.await(() -> h.screenBytes().contains(KeyBindings.PASTE_ON), "bracketed paste switched on");
        PlaceholderView search = (PlaceholderView) h.app.viewManager().view(ViewId.SEARCH);

        h.send("ls ");
        h.send(KeyBindings.PASTE_BEGIN + "echo one\r\necho two\r\n" + KeyBindings.PASTE_END);
        String f = h.awaitFrame(s -> s.contains("[+1 line]"), "paste marker");
        assertTrue(f.contains("> ls echo one↵echo two"), f);
        assertTrue(h.onLoop(search::submitted).isEmpty(), "nothing submitted by the paste");
        assertFalse(h.onLoop(search::received).stream().anyMatch(k -> k.startsWith("ENTER")), "no Enter key from the paste");

        h.send("\r");
        TuiHarness.await(() -> {
            try {
                return h.onLoop(search::submitted).size() == 1;
            } catch (Exception e) {
                return false;
            }
        }, "submitted by a typed Enter");
        assertEquals(List.of("ls echo one↵echo two"), h.onLoop(search::submitted));

        // wide characters: the terminal cursor sits after them
        h.send("日本語");
        h.awaitFrame(s -> s.contains("> 日本語"), "wide text");
        TuiHarness.await(() -> h.app.lastFrame().cursorColumn() == 8, "cursor after 3 wide chars");
        h.send("\033[D");
        TuiHarness.await(() -> h.app.lastFrame().cursorColumn() == 6, "cursor back one wide char");
        assertEquals(22, h.app.lastFrame().cursorRow(), "cursor on the prompt row");

        // the same widget as a filter prompt in the Sources view
        h.send("\033OR");
        h.awaitView(ViewId.SOURCES);
        h.awaitFrame(s -> s.contains("> type to filter") && s.contains("filter"), "filter prompt");
        h.send("\033[5~"); // PgUp, recorded by the key probe
        h.send("PAGE");
        f = h.awaitFrame(s -> s.contains("(filter: PAGE)") && s.contains("> PAGE"), "filtered");
        assertTrue(f.contains("PAGE_UP"), f);
        assertFalse(f.contains("   CHAR"), "non-matching probe entries are filtered out: " + f);
        assertEquals(6, h.app.lastFrame().cursorColumn());
        // Search keeps its own line
        h.send("\033OQ");
        h.awaitView(ViewId.SEARCH);
        h.awaitFrame(s -> s.contains("> 日本語"), "search line kept");

        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
        String raw = h.screenBytes();
        assertTrue(raw.lastIndexOf(KeyBindings.PASTE_OFF) > raw.lastIndexOf(KeyBindings.PASTE_ON), "bracketed paste switched off on exit");
    }

    @Test
    void headless_bracketedPasteCanBeSwitchedOff() throws Exception {
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        o.bracketedPaste = false;
        h = new TuiHarness(80, 24, o);
        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
        assertFalse(h.screenBytes().contains(KeyBindings.PASTE_ON));
        assertFalse(h.screenBytes().contains(KeyBindings.PASTE_OFF));
    }
}
