// @file_purpose Unit tests of the TUI prompt line editor (ticket 1991) without a terminal: every EditAction, kill buffer, undo, double Esc, Esc+digit, UTF-8/combining/wide cursor math, and JLine KeyMap/BindingReader decoding of plain and keypad-mode sequences
// @keywords LineEditorTest LineEditor EditAction PromptLineBuffer grapheme combining wide displayColumn kill yank undo double Esc fake clock BindingReader NonBlocking keypad SS3 Ctrl+Left Alt+B
import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import lynxindex.PromptLineBuffer;
import lynxindex.tui.EditAction;
import lynxindex.tui.KeyAction;
import lynxindex.tui.KeyBindings;
import lynxindex.tui.KeyEvent;
import lynxindex.tui.LineEditor;
import lynxindex.tui.LineEditor.Result;
import org.jline.keymap.BindingReader;
import org.jline.keymap.KeyMap;
import org.jline.utils.NonBlocking;
import org.junit.jupiter.api.Test;

class LineEditorTest {

    /** Fake clock in ms. */
    private long now = 1_000;

    private LineEditor editor() {
        return new LineEditor(400, 50, () -> now);
    }

    private static KeyEvent key(KeyAction a) { return KeyEvent.of(a); }

    private static KeyEvent ch(String s) { return new KeyEvent(KeyAction.CHAR, s); }

    private static void type(LineEditor e, String s) {
        s.codePoints().forEach(cp -> e.handle(ch(new String(Character.toChars(cp)))));
    }

    // ------------------------------------------------------------------ movement and insert

    @Test
    void insertMovesAndHomeEnd() {
        LineEditor e = editor();
        type(e, "helo");
        assertEquals(Result.MOVED, e.handle(key(KeyAction.LEFT)));
        assertEquals(Result.CHANGED, e.handle(ch("l")));
        assertEquals("hello", e.text());
        assertEquals(4, e.cursorIndex());
        assertEquals(Result.MOVED, e.handle(key(KeyAction.HOME)));
        assertEquals(0, e.cursorIndex());
        assertEquals(Result.NONE, e.handle(key(KeyAction.LEFT)), "left at start has no effect");
        assertEquals(Result.MOVED, e.handle(key(KeyAction.END)));
        assertEquals(5, e.cursorIndex());
        assertEquals(Result.NONE, e.handle(key(KeyAction.RIGHT)));
        e.handle(key(KeyAction.CTRL_A));
        assertEquals(0, e.cursorIndex());
        e.handle(key(KeyAction.RIGHT));
        assertEquals(1, e.cursorIndex());
        e.handle(key(KeyAction.CTRL_E));
        assertEquals(5, e.cursorIndex());
    }

    @Test
    void wordMoves() {
        LineEditor e = editor();
        type(e, "one two  three");
        e.handle(key(KeyAction.WORD_LEFT));
        assertEquals(9, e.cursorIndex());
        e.handle(key(KeyAction.WORD_LEFT));
        assertEquals(4, e.cursorIndex());
        e.handle(key(KeyAction.WORD_LEFT));
        assertEquals(0, e.cursorIndex());
        assertEquals(Result.NONE, e.handle(key(KeyAction.WORD_LEFT)));
        e.handle(key(KeyAction.WORD_RIGHT));
        assertEquals(4, e.cursorIndex());
        e.handle(key(KeyAction.WORD_RIGHT));
        assertEquals(9, e.cursorIndex());
        e.handle(key(KeyAction.WORD_RIGHT));
        assertEquals(14, e.cursorIndex());
    }

    @Test
    void backspaceAndDelete() {
        LineEditor e = editor();
        type(e, "abcd");
        e.handle(key(KeyAction.LEFT));
        e.handle(key(KeyAction.LEFT));
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.BACKSPACE)));
        assertEquals("acd", e.text());
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.DELETE)));
        assertEquals("ad", e.text());
        assertEquals(1, e.cursorIndex());
        e.handle(key(KeyAction.HOME));
        assertEquals(Result.NONE, e.handle(key(KeyAction.BACKSPACE)));
        e.handle(key(KeyAction.END));
        assertEquals(Result.NONE, e.handle(key(KeyAction.DELETE)));
        assertEquals("ad", e.text());
    }

    // ------------------------------------------------------------------ kill buffer

    @Test
    void killToEndToStartAndYank() {
        LineEditor e = editor();
        type(e, "hello world");
        for (int i = 0; i < 5; i++) e.handle(key(KeyAction.LEFT));
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.CTRL_K)));
        assertEquals("hello ", e.text());
        assertEquals("world", e.killBuffer());
        e.handle(key(KeyAction.HOME));
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.CTRL_Y)));
        assertEquals("worldhello ", e.text());
        assertEquals(5, e.cursorIndex());
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.CTRL_U)));
        assertEquals("hello ", e.text());
        assertEquals("world", e.killBuffer());
        assertEquals(0, e.cursorIndex());
        e.handle(key(KeyAction.END));
        e.handle(key(KeyAction.CTRL_Y));
        assertEquals("hello world", e.text());
    }

    @Test
    void ctrlWKillsWordBeforeCursorAndConsecutiveKillsAccumulate() {
        LineEditor e = editor();
        type(e, "git log  --oneline");
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.CTRL_W)));
        assertEquals("git log  ", e.text());
        assertEquals("--oneline", e.killBuffer());
        e.handle(key(KeyAction.CTRL_W));
        assertEquals("git ", e.text());
        assertEquals("log  --oneline", e.killBuffer(), "backward kills prepend");
        e.handle(key(KeyAction.LEFT)); // breaks the kill run
        e.handle(key(KeyAction.CTRL_K));
        assertEquals("git", e.text());
        assertEquals(" ", e.killBuffer(), "a new kill run replaces the buffer");
        e.handle(key(KeyAction.HOME));
        e.handle(key(KeyAction.CTRL_K));
        e.handle(key(KeyAction.CTRL_K)); // empty kill keeps the buffer
        assertEquals("", e.text());
        assertEquals("git", e.killBuffer());
    }

    @Test
    void yankWithEmptyKillBufferDoesNothing() {
        LineEditor e = editor();
        type(e, "x");
        assertEquals(Result.NONE, e.handle(key(KeyAction.CTRL_Y)));
        assertEquals("x", e.text());
    }

    // ------------------------------------------------------------------ undo

    @Test
    void undoRevertsTypingRunsAndEachEdit() {
        LineEditor e = editor();
        assertEquals(Result.NONE, e.handle(key(KeyAction.UNDO)));
        type(e, "abc");
        e.handle(key(KeyAction.LEFT));
        type(e, "XY");
        assertEquals("abXYc", e.text());
        e.handle(key(KeyAction.BACKSPACE));
        e.handle(key(KeyAction.BACKSPACE));
        assertEquals("abc", e.text());
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.UNDO)));
        assertEquals("abXYc", e.text(), "the Backspace run is one step");
        assertEquals(4, e.cursorIndex());
        e.handle(key(KeyAction.UNDO));
        assertEquals("abc", e.text(), "the typed run XY is one step");
        assertEquals(2, e.cursorIndex());
        e.handle(key(KeyAction.UNDO));
        assertEquals("", e.text());
        assertFalse(e.canUndo());
    }

    @Test
    void undoRevertsKillYankClearAndSet() {
        LineEditor e = editor();
        type(e, "one two");
        e.handle(key(KeyAction.CTRL_W));
        e.handle(key(KeyAction.CTRL_Y));
        e.handle(key(KeyAction.CTRL_Y));
        assertEquals("one twotwo", e.text());
        e.handle(key(KeyAction.UNDO));
        e.handle(key(KeyAction.UNDO));
        assertEquals("one ", e.text());
        e.handle(key(KeyAction.UNDO));
        assertEquals("one two", e.text());
        e.handle(key(KeyAction.ESC));
        now += 100;
        e.handle(key(KeyAction.ESC));
        assertEquals("", e.text());
        e.handle(key(KeyAction.UNDO));
        assertEquals("one two", e.text(), "double-Esc clear is undoable");
        e.set("history entry");
        e.handle(key(KeyAction.UNDO));
        assertEquals("one two", e.text());
        e.reset("");
        assertFalse(e.canUndo());
    }

    @Test
    void insertTextIsOneUndoStepOfItsOwn() {
        LineEditor e = editor();
        type(e, "ab");
        e.insertText("PASTE");
        type(e, "c");
        assertEquals("abPASTEc", e.text());
        e.handle(key(KeyAction.UNDO));
        assertEquals("abPASTE", e.text());
        e.handle(key(KeyAction.UNDO));
        assertEquals("ab", e.text());
    }

    // ------------------------------------------------------------------ Esc

    @Test
    void singleEscDoesNotEdit() {
        LineEditor e = editor();
        type(e, "abc");
        assertEquals(Result.NOT_HANDLED, e.handle(key(KeyAction.ESC)));
        assertEquals("abc", e.text());
        now += 401;
        assertEquals(Result.NOT_HANDLED, e.handle(key(KeyAction.ESC)), "second Esc too late");
        assertEquals("abc", e.text());
    }

    @Test
    void fastDoubleEscClearsLine() {
        LineEditor e = editor();
        type(e, "abc");
        e.handle(key(KeyAction.ESC));
        now += 400;
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.ESC)));
        assertEquals("", e.text());
        now += 10;
        assertEquals(Result.NOT_HANDLED, e.handle(key(KeyAction.ESC)), "third Esc starts a new pair");
        now += 10;
        assertEquals(Result.NONE, e.handle(key(KeyAction.ESC)), "clearing an empty line");
    }

    @Test
    void keyBetweenEscPressesCancelsDoubleEsc() {
        LineEditor e = editor();
        type(e, "abc");
        e.handle(key(KeyAction.ESC));
        e.handle(key(KeyAction.LEFT));
        assertEquals(Result.NOT_HANDLED, e.handle(key(KeyAction.ESC)));
        assertEquals("abc", e.text());
    }

    @Test
    void doubleEscWindowIsConfigurable() {
        LineEditor e = new LineEditor(1000, 50, () -> now);
        type(e, "abc");
        e.handle(key(KeyAction.ESC));
        now += 900;
        assertEquals(Result.CHANGED, e.handle(key(KeyAction.ESC)));
        assertEquals("", e.text());
    }

    @Test
    void escThenDigitWithinKeyTimeoutIsAViewKey() {
        LineEditor e = editor();
        type(e, "ab");
        e.handle(key(KeyAction.ESC));
        now += 20;
        assertEquals(Result.NOT_HANDLED, e.handle(ch("6")));
        assertEquals("ab", e.text());
        e.handle(key(KeyAction.ESC));
        now += 51;
        assertEquals(Result.CHANGED, e.handle(ch("6")), "digit after the key timeout is text");
        assertEquals("ab6", e.text());
        e.handle(key(KeyAction.ESC));
        assertEquals(Result.CHANGED, e.handle(ch("x")), "only digits are view keys");
        assertEquals("ab6x", e.text());
    }

    @Test
    void nonEditingKeysAreNotHandled() {
        LineEditor e = editor();
        for (KeyAction a : new KeyAction[] {KeyAction.ENTER, KeyAction.TAB, KeyAction.UP, KeyAction.DOWN,
                KeyAction.PAGE_UP, KeyAction.HELP, KeyAction.EXIT, KeyAction.CTRL_C, KeyAction.OTHER}) {
            assertEquals(Result.NOT_HANDLED, e.handle(key(a)), a.name());
        }
        assertNull(EditAction.of(KeyAction.ENTER));
        assertEquals(EditAction.LINE_START, EditAction.of(KeyAction.HOME));
        assertEquals(EditAction.LINE_START, EditAction.of(KeyAction.CTRL_A));
        assertEquals(EditAction.LINE_END, EditAction.of(KeyAction.CTRL_E));
    }

    // ------------------------------------------------------------------ UTF-8, combining, wide

    @Test
    void utf8AndSurrogatePairsMoveAsOneUnit() {
        LineEditor e = editor();
        type(e, "aä😀");
        assertEquals("aä😀".length(), e.cursorIndex());
        assertEquals(4, e.displayColumn(), "a=1, ä=1, emoji=2");
        e.handle(key(KeyAction.LEFT));
        assertEquals(2, e.cursorIndex(), "left skips the whole surrogate pair");
        assertEquals(2, e.displayColumn());
        e.handle(key(KeyAction.BACKSPACE));
        assertEquals("a😀", e.text());
        e.handle(key(KeyAction.DELETE));
        assertEquals("a", e.text());
    }

    @Test
    void combiningMarksAreOneGraphemeWithZeroWidth() {
        LineEditor e = editor();
        type(e, "éx"); // e + COMBINING ACUTE ACCENT, x
        assertEquals(3, e.cursorIndex());
        assertEquals(2, e.displayColumn());
        e.handle(key(KeyAction.LEFT));
        e.handle(key(KeyAction.LEFT));
        assertEquals(0, e.cursorIndex(), "e+accent is skipped as one");
        e.handle(key(KeyAction.RIGHT));
        assertEquals(2, e.cursorIndex());
        assertEquals(1, e.displayColumn());
        e.handle(key(KeyAction.BACKSPACE));
        assertEquals("x", e.text(), "backspace removes base and mark together");
        e.handle(key(KeyAction.HOME));
        e.apply(EditAction.INSERT, "ä"); // a + COMBINING DIAERESIS
        assertEquals(2, e.cursorIndex());
        e.handle(key(KeyAction.HOME));
        e.handle(key(KeyAction.DELETE));
        assertEquals("x", e.text());
    }

    @Test
    void wideCharactersCountTwoColumns() {
        LineEditor e = editor();
        type(e, "日本語 ok");
        assertEquals(9, e.displayColumn());
        e.handle(key(KeyAction.WORD_LEFT));
        assertEquals(4, e.cursorIndex());
        assertEquals(7, e.displayColumn());
        e.handle(key(KeyAction.WORD_LEFT));
        e.handle(key(KeyAction.RIGHT));
        assertEquals(1, e.cursorIndex());
        assertEquals(2, e.displayColumn());
        e.handle(key(KeyAction.CTRL_K));
        assertEquals("日", e.text());
        assertEquals("本語 ok", e.killBuffer());
    }

    @Test
    void zwjEmojiSequenceIsOneGrapheme() {
        LineEditor e = editor();
        String family = "👨‍👩‍👧"; // man ZWJ woman ZWJ girl
        e.apply(EditAction.INSERT, "a" + family + "b");
        e.handle(key(KeyAction.LEFT));
        e.handle(key(KeyAction.LEFT));
        assertEquals(1, e.cursorIndex());
        e.handle(key(KeyAction.DELETE));
        assertEquals("ab", e.text());
    }

    @Test
    void bufferColumnMath() {
        PromptLineBuffer b = new PromptLineBuffer();
        b.set("日x");
        assertEquals(3, b.displayWidth());
        assertEquals(2, b.cursorColumn());
        b.setCursorIndex(1);
        assertEquals(2, b.displayColumn());
        b.set("é", 1); // index inside the grapheme snaps back to its start
        assertEquals(0, b.cursorIndex());
        assertEquals(0, PromptLineBuffer.displayWidth("́"));
        assertEquals(2, PromptLineBuffer.displayWidth("😀"));
    }

    // ------------------------------------------------------------------ key map decoding

    @Test
    void keyMapMapsEditingSequencesInPlainAndKeypadMode() {
        KeyMap<KeyAction> km = KeyBindings.defaults().buildKeyMap(null, 50);
        assertEquals(EditAction.LEFT, EditAction.of(km.getBound("\033[D")), "plain");
        assertEquals(EditAction.LEFT, EditAction.of(km.getBound("\033OD")), "keypad mode");
        assertEquals(EditAction.RIGHT, EditAction.of(km.getBound("\033[C")));
        assertEquals(EditAction.RIGHT, EditAction.of(km.getBound("\033OC")));
        for (String s : new String[] {"\033[H", "\033OH", "\033[1~", "\033[7~", "\001"}) {
            assertEquals(EditAction.LINE_START, EditAction.of(km.getBound(s)), s);
        }
        for (String s : new String[] {"\033[F", "\033OF", "\033[4~", "\033[8~", "\005"}) {
            assertEquals(EditAction.LINE_END, EditAction.of(km.getBound(s)), s);
        }
        for (String s : new String[] {"\033b", "\033B", "\033[1;5D", "\033[1;3D", "\033[5D", "\033O5D", "\033Od"}) {
            assertEquals(EditAction.WORD_LEFT, EditAction.of(km.getBound(s)), s);
        }
        for (String s : new String[] {"\033f", "\033F", "\033[1;5C", "\033[1;3C", "\033[5C", "\033O5C", "\033Oc"}) {
            assertEquals(EditAction.WORD_RIGHT, EditAction.of(km.getBound(s)), s);
        }
        assertEquals(EditAction.BACKSPACE, EditAction.of(km.getBound("\177")));
        assertEquals(EditAction.BACKSPACE, EditAction.of(km.getBound("\b")));
        assertEquals(EditAction.DELETE, EditAction.of(km.getBound("\033[3~")));
        assertEquals(EditAction.KILL_TO_START, EditAction.of(km.getBound("\025")));
        assertEquals(EditAction.KILL_TO_END, EditAction.of(km.getBound("\013")));
        assertEquals(EditAction.KILL_WORD_BACK, EditAction.of(km.getBound("\027")));
        assertEquals(EditAction.YANK, EditAction.of(km.getBound("\031")));
        assertEquals(EditAction.UNDO, EditAction.of(km.getBound("\037")));
        assertEquals(EditAction.ESC, EditAction.of(km.getBound("\033")));
        assertEquals(KeyAction.HELP, km.getBound("\0331"), "Esc+digit stays a view key");
    }

    @Test
    void configuredGlobalKeyOverridesEditingKey() {
        KeyMap<KeyAction> km = KeyBindings.parse("exit=Ctrl+K").buildKeyMap(null, 50);
        assertEquals(KeyAction.EXIT, km.getBound("\013"));
    }

    /** Decodes a byte stream through JLine's BindingReader exactly like the TUI input thread. */
    private static List<KeyEvent> decode(String input) throws Exception {
        KeyMap<KeyAction> km = KeyBindings.defaults().buildKeyMap(null, 50);
        BindingReader r = new BindingReader(NonBlocking.nonBlocking("test", new StringReader(input)));
        List<KeyEvent> out = new ArrayList<>();
        KeyAction a;
        while ((a = r.readBinding(km, null, true)) != null) out.add(new KeyEvent(a, r.getLastBinding()));
        return out;
    }

    @Test
    void bindingReaderStreamDrivesTheEditor() throws Exception {
        String input = "one two"
            + "\033[1;5D"   // Ctrl+Left
            + "\033b"       // Alt+B
            + "\033OC"      // keypad-mode Right
            + "X"
            + "\005"        // Ctrl+E
            + "\027"        // Ctrl+W
            + "\001"        // Ctrl+A
            + "\031"        // Ctrl+Y
            + " äö"
            + "\033[D"      // plain Left
            + "\177";       // Backspace
        List<KeyEvent> events = decode(input);
        LineEditor e = editor();
        for (KeyEvent ev : events) {
            assertNotEquals(KeyAction.OTHER, ev.action(), "undecoded " + ev);
            assertNotEquals(KeyAction.ESC, ev.action(), "Esc split off a sequence: " + events);
            e.handle(ev);
        }
        assertEquals("two öoXne ", e.text());
        assertEquals(4, e.cursorIndex());
    }
}
