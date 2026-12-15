// @file_purpose Tests of the TUI completion popup (ticket 2002): Tab opens it, Tab/Down/Up move the selection and scroll, Enter accepts without submitting, one Esc closes and a second clears, typing filters, size rules (8 rows max, shrinks, hidden below 40x10), anchor column, no leftovers, headless diff redraw and resize
// @keywords CompletionPopupTest CompletionPopup popup Tab Down Up Enter Esc double Esc filter scroll MAX_ROWS hidden 40x10 anchorColumn leftover diff redraw resize ExternalTerminal auto_refresh_
import lynxindex.PromptInputHistory;
import lynxindex.tui.Completer;
import lynxindex.tui.Completer.ArgSpec;
import lynxindex.tui.Completer.CommandSpec;
import lynxindex.tui.Completer.ValueType;
import lynxindex.tui.CompletionPopup;
import lynxindex.tui.HistoryLineEditor;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import lynxindex.tui.Overlay;
import lynxindex.tui.PlaceholderView;
import lynxindex.tui.PromptWidget;
import lynxindex.tui.Text;
import lynxindex.tui.TuiApp;
import lynxindex.tui.View;
import lynxindex.tui.ViewId;
import lynxindex.tui.ViewManager;
import org.jline.terminal.Size;
import org.jline.utils.AttributedString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
public class CompletionPopupTest {

    @TempDir
    Path dir;

    private TuiHarness h;
    private long now = 1000;

    @AfterEach
    void tearDown() throws Exception {
        if (h != null) h.close();
    }

    // ================================================================== helpers

    /** alpha, beta (options --item_a/--item_b) and item00..item11 (12 candidates, for scrolling). */
    private Completer completer() {
        List<CommandSpec> specs = new ArrayList<>();
        specs.add(new CommandSpec("alpha", "The first command", null, List.of()));
        specs.add(new CommandSpec("beta", "Has options", null, List.of(
            new ArgSpec("item_a", "Option A", ValueType.STRING, false, null),
            new ArgSpec("item_b", "Option B", ValueType.STRING, false, null))));
        for (int i = 0; i < 12; i++) {
            specs.add(new CommandSpec(String.format("item%02d", i), "Description " + i, null, List.of()));
        }
        return new Completer(specs, List::of, dir);
    }

    private PromptWidget widget(List<String> submitted) {
        LineEditor ed = new LineEditor(400, 50, () -> now);
        PromptWidget w = PromptWidget.withHistory(new HistoryLineEditor(ed, new PromptInputHistory()))
            .completion(completer());
        if (submitted != null) w.onSubmit(submitted::add);
        return w;
    }

    private static void type(PromptWidget w, String s) {
        s.codePoints().forEach(cp -> w.handle(new KeyEvent(KeyAction.CHAR, new String(Character.toChars(cp)))));
    }

    private static void key(PromptWidget w, KeyAction a, int times) {
        for (int i = 0; i < times; i++) w.handle(KeyEvent.of(a));
    }

    private static List<String> plain(List<AttributedString> box) {
        List<String> out = new ArrayList<>();
        for (AttributedString l : box) out.add(l.toString());
        return out;
    }

    /** A minimal view around one widget, so frames contain nothing but the prompt and the popup. */
    private static View viewOf(PromptWidget w) {
        return new View() {
            @Override public String title() { return "Search"; }
            @Override public List<AttributedString> render(int width, int height) {
                List<AttributedString> out = new ArrayList<>();
                for (int i = 0; i < height; i++) out.add(new AttributedString("output line " + i));
                return out;
            }
            @Override public boolean onKey(KeyEvent e) { return w.handle(e) != LineEditor.Result.NOT_HANDLED; }
            @Override public boolean wantsPrompt() { return true; }
            @Override public PromptLine prompt(int width) { return w.render(width); }
            @Override public Overlay overlay() { return w.overlay(); }
        };
    }

    // ================================================================== keys

    @Test
    void tabOpensThePopupWithDescriptions_uniqueTabDoesNot() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        assertEquals("item", w.text(), "common prefix equals the word");
        assertTrue(p.isOpen());
        assertEquals(12, p.completion().candidates().size());
        assertEquals(-1, p.selectedIndex());
        List<String> box = plain(p.render(80, 19));
        assertEquals(CompletionPopup.MAX_ROWS + 2, box.size(), "8 rows plus borders: " + box);
        assertTrue(box.get(0).contains("12 matches"), box.get(0));
        assertTrue(box.get(1).contains("item00  Description 0"), box.get(1));
        assertTrue(box.get(8).contains("item07"), box.get(8));

        w.clear();
        type(w, "alp");
        key(w, KeyAction.TAB, 1);
        assertEquals("alpha ", w.text());
        assertFalse(p.isOpen(), "a unique candidate is inserted, no popup");
    }

    @Test
    void tabAndDownMoveForward_upMovesBack_listScrollsWithTheSelection() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 2);
        assertEquals(0, p.selectedIndex());
        assertEquals("item00 ", w.text());
        key(w, KeyAction.DOWN, 8);
        assertEquals(8, p.selectedIndex());
        assertEquals("item08 ", w.text());
        List<AttributedString> box = p.render(80, 19);
        assertEquals(1, p.firstRow(), "scrolled by one to keep the selection visible");
        assertTrue(box.get(0).toString().contains("9/12"), box.get(0).toString());
        AttributedString last = box.get(8);
        assertTrue(last.toString().contains("item08"), last.toString());
        assertEquals(Text.SELECTED, last.styleAt(2), "selected row highlighted: " + last.toAnsi());
        assertNotEquals(Text.SELECTED, box.get(7).styleAt(2));

        key(w, KeyAction.UP, 1);
        assertEquals(7, p.selectedIndex());
        assertEquals("item07 ", w.text());
        key(w, KeyAction.TAB, 1);
        assertEquals(8, p.selectedIndex(), "Tab moves forward too");
        key(w, KeyAction.UP, 9);
        assertEquals(11, p.selectedIndex(), "Up wraps around");
        p.render(80, 19);
        assertEquals(4, p.firstRow(), "last page");
    }

    @Test
    void upAndDownMoveImmediatelyAfterTypingFiltered() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        type(w, "1");
        assertTrue(p.isOpen());
        assertEquals(List.of("item10", "item11"),
            p.completion().candidates().stream().map(Completer.Candidate::text).toList());
        key(w, KeyAction.DOWN, 1);
        assertEquals(0, p.selectedIndex());
        assertEquals("item10 ", w.text());
        w.clear();
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        key(w, KeyAction.UP, 1);
        assertEquals(11, p.selectedIndex(), "Up starts from the end");
        assertEquals("item11 ", w.text());
    }

    @Test
    void enterAcceptsTheSelectionWithoutSubmitting_withoutSelectionItSubmits() {
        List<String> submitted = new ArrayList<>();
        PromptWidget w = widget(submitted);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 3);
        assertEquals("item01 ", w.text());
        key(w, KeyAction.ENTER, 1);
        assertFalse(p.isOpen());
        assertEquals("item01 ", w.text());
        assertTrue(submitted.isEmpty(), "accepting does not submit");
        key(w, KeyAction.ENTER, 1);
        assertEquals(List.of("item01 "), submitted);

        type(w, "item");
        key(w, KeyAction.TAB, 1);
        assertTrue(p.isOpen());
        key(w, KeyAction.ENTER, 1);
        assertFalse(p.isOpen());
        assertEquals(List.of("item01 ", "item"), submitted, "nothing selected: Enter submits the line");
    }

    @Test
    void singleEscCloses_secondEscClearsTheLine() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 2);
        assertTrue(p.isOpen());
        assertEquals(LineEditor.Result.CHANGED, w.handle(KeyEvent.of(KeyAction.ESC)));
        assertFalse(p.isOpen(), "one Esc closes the popup");
        assertEquals("item00 ", w.text(), "and keeps the line");
        now += 100;
        w.handle(KeyEvent.of(KeyAction.ESC));
        assertEquals("", w.text(), "the second Esc of a double Esc clears the line");

        // a slow second Esc does not clear
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        w.handle(KeyEvent.of(KeyAction.ESC));
        now += 1000;
        w.handle(KeyEvent.of(KeyAction.ESC));
        assertEquals("item", w.text());
    }

    @Test
    void typingKeepsFiltering_closesWhenNothingMatchesOrTheWordEnds() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 2);
        assertEquals("item00 ", w.text());
        key(w, KeyAction.BACKSPACE, 2); // "item0"
        assertTrue(p.isOpen());
        assertEquals(10, p.completion().candidates().size());
        assertEquals(-1, p.selectedIndex(), "filtering drops the selection");
        type(w, "x");
        assertFalse(p.isOpen(), "no match closes");

        w.clear();
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        type(w, "0");
        assertTrue(p.isOpen());
        type(w, " ");
        assertFalse(p.isOpen(), "a space ends the word: the popup closes");

        w.clear();
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        key(w, KeyAction.LEFT, 1);
        assertFalse(p.isOpen(), "other keys close the popup");
        assertEquals("item", w.text());
        assertEquals(3, w.editor().cursorIndex(), "and are processed normally");
    }

    @Test
    void downAndUpGoToTheHistoryWhenClosed() {
        PromptWidget w = widget(new ArrayList<>());
        type(w, "alpha");
        key(w, KeyAction.ENTER, 1);
        key(w, KeyAction.UP, 1);
        assertEquals("alpha", w.text());
        assertFalse(w.overlay().isOpen());
    }

    @Test
    void ctrlRSearchIsNotDisturbed() {
        PromptWidget w = widget(new ArrayList<>());
        type(w, "item03");
        key(w, KeyAction.ENTER, 1);
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        key(w, KeyAction.CTRL_R, 1);
        assertFalse(w.overlay().isOpen(), "Ctrl+R closes the popup");
        assertTrue(w.history().isSearching());
        key(w, KeyAction.TAB, 1); // accepts the match like any other key; no popup during the search
        assertFalse(w.history().isSearching());
    }

    // ================================================================== drawing

    @Test
    void popupShrinksWithHeightAndIsHiddenBelow40x10() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "item");
        key(w, KeyAction.TAB, 1);
        assertEquals(10, p.render(80, 19).size());
        assertEquals(6, p.render(80, 6).size(), "4 rows on 6 content rows");
        assertEquals(CompletionPopup.MIN_CONTENT_ROWS, 6);
        assertEquals(6, p.render(40, 6).size(), "40x10: 6 content rows");
        assertTrue(p.render(39, 19).isEmpty(), "39 columns: hidden");
        assertTrue(p.render(80, 5).isEmpty(), "9 rows: hidden");
        assertTrue(p.isOpen());
        assertFalse(p.isVisible());
        // keys act as if closed while hidden: Down is a history key again
        key(w, KeyAction.DOWN, 1);
        assertFalse(p.isOpen());
        // box width stays inside the terminal
        key(w, KeyAction.TAB, 1);
        for (AttributedString l : p.render(40, 6)) assertTrue(l.columnLength() <= 40, l.toString());
    }

    @Test
    void popupLinesUpWithTheWord() {
        PromptWidget w = widget(null);
        CompletionPopup p = w.overlay();
        type(w, "beta --it");
        key(w, KeyAction.TAB, 1);
        assertEquals("beta --item_", w.text());
        assertTrue(p.isOpen());
        w.render(80);
        p.render(80, 19);
        assertEquals(5, p.anchorColumn(), "box border two columns left of the word at column 7");

        ViewManager vm = new ViewManager(Map.of(ViewId.SEARCH, viewOf(w)), null, null);
        ViewManager.Frame f = vm.render(80, 24);
        List<String> lines = f.plainLines();
        int prompt = f.cursorRow();
        assertTrue(lines.get(prompt).startsWith("> beta --item_"), lines.get(prompt));
        String lastRow = lines.get(prompt - 2); // the row above the separator
        assertEquals('┗', lastRow.charAt(5), lastRow);
        assertEquals("--item_a", lines.get(prompt - 4).substring(7, 15), lines.get(prompt - 4));
    }

    @Test
    void closingLeavesNoCharactersBehind() {
        PromptWidget w = widget(null);
        ViewManager vm = new ViewManager(Map.of(ViewId.SEARCH, viewOf(w)), null, null);
        type(w, "item");
        List<String> before = vm.render(80, 24).plainLines();
        vm.handleKey(KeyEvent.of(KeyAction.TAB));
        List<String> open = vm.render(80, 24).plainLines();
        assertNotEquals(before, open);
        assertTrue(String.join("\n", open).contains("item05"));
        vm.handleKey(KeyEvent.of(KeyAction.ESC));
        assertEquals(before, vm.render(80, 24).plainLines(), "the frame after Esc equals the one before Tab");
        // the same after filtering to nothing
        vm.handleKey(KeyEvent.of(KeyAction.TAB));
        vm.handleKey(new KeyEvent(KeyAction.CHAR, "x"));
        vm.handleKey(KeyEvent.of(KeyAction.BACKSPACE));
        assertEquals(before, vm.render(80, 24).plainLines());
    }

    // ================================================================== headless terminal

    @Test
    void headless_popupFollowsTypingKeysAndResize_withDiffRedraw() throws Exception {
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        h = new TuiHarness(80, 24, o);
        PlaceholderView search = (PlaceholderView) h.app.viewManager().view(ViewId.SEARCH);
        String empty = h.awaitFrame(s -> s.contains("> type a command"), "prompt");

        h.send("auto\t");
        String f = h.awaitFrame(s -> s.contains("auto_refresh_trigger"), "popup with the auto_refresh_ commands");
        assertTrue(f.contains("> auto_refresh_"), f);
        assertTrue(f.contains("5 matches"), f);

        // Down: selection moves; only a few bytes are sent (diff redraw, no clear screen)
        int mark = h.screenBytes().length();
        int frames = h.app.frameCount();
        h.send("\033[B");
        f = h.awaitFrame(s -> s.contains("1/5"), "first candidate selected");
        assertTrue(f.contains("> auto_refresh_add "), f);
        TuiHarness.await(() -> h.app.frameCount() > frames, "redrawn");
        String delta = h.screenBytes().substring(mark);
        assertFalse(delta.contains("\033[2J"), "no full clear");
        assertTrue(delta.length() < 600, "diff redraw only, got " + delta.length() + " chars");

        // typing filters
        h.send("\177\177\177\177l");
        f = h.awaitFrame(s -> s.contains("1 match"), "filtered to auto_refresh_list");
        assertTrue(f.contains("auto_refresh_list"), f);

        // resize: shrinks, then hidden below 40x10, back again
        h.send("\177");
        h.awaitFrame(s -> s.contains("5 matches"), "back to 5");
        h.terminal.setSize(new Size(60, 10)); // 6 content rows: 4 candidates
        f = h.awaitFrame(s -> s.contains("5 matches") && s.split("\n").length == 10, "shrunk");
        assertTrue(f.contains("auto_refresh_set") && !f.contains("auto_refresh_trigger"), f);
        h.terminal.setSize(new Size(39, 10));
        h.awaitFrame(s -> !s.contains("matches") && s.split("\n")[0].length() <= 39, "hidden at 39 columns");
        h.terminal.setSize(new Size(80, 24));
        h.awaitFrame(s -> s.contains("5 matches"), "shown again");

        // Esc closes, a fast second Esc clears the line; nothing left over
        h.send("\033");
        f = h.awaitFrame(s -> !s.contains("matches"), "closed by Esc");
        assertTrue(f.contains("> auto_refresh_"), f);
        h.send("\033");
        f = h.awaitFrame(s -> s.contains("> type a command"), "line cleared by the second Esc");
        assertEquals(stripProbe(empty), stripProbe(f), "no leftover characters");
        assertTrue(h.onLoop(search::submitted).isEmpty(), "nothing submitted");

        h.send("\033[21~");
        h.confirmExit();
        h.awaitEnd();
    }

    /** The frame without blank and key probe lines (the probe lists the keys sent). */
    private static String stripProbe(String frame) {
        StringBuilder sb = new StringBuilder();
        for (String l : frame.split("\n")) if (!l.startsWith("   ") && !l.isBlank()) sb.append(l).append('\n');
        return sb.toString();
    }
}
