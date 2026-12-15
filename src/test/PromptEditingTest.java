// @file_purpose Unit tests for PromptLineBuffer (cursor editing on grapheme boundaries, kill, word jumps)
// @keywords PromptEditingTest PromptLineBuffer insert backspace deleteForward wordLeft killToEnd code point cursorColumn
import static org.junit.jupiter.api.Assertions.*;

import lynxindex.PromptLineBuffer;
import org.junit.jupiter.api.Test;

class PromptEditingTest {

    private static PromptLineBuffer buf(String s) { PromptLineBuffer b = new PromptLineBuffer(); b.set(s); return b; }

    @Test
    void insertAtCursor() {
        PromptLineBuffer b = buf("helo");
        b.moveLeft();
        b.insert('l');
        assertEquals("hello", b.text());
        assertEquals(4, b.cursorColumn());
    }

    @Test
    void backspaceAndDeleteMidLine() {
        PromptLineBuffer b = buf("abcd");
        b.moveLeft(); b.moveLeft();
        b.backspace();
        assertEquals("acd", b.text());
        b.deleteForward();
        assertEquals("ad", b.text());
        assertEquals(1, b.cursorColumn());
        b.home(); b.backspace(); assertEquals("ad", b.text());
        b.end(); b.deleteForward(); assertEquals("ad", b.text());
    }

    @Test
    void homeEndAndBounds() {
        PromptLineBuffer b = buf("abc");
        b.moveRight();
        assertEquals(3, b.cursorColumn());
        b.home(); b.moveLeft();
        assertEquals(0, b.cursorColumn());
        b.end();
        assertEquals(3, b.cursorColumn());
    }

    @Test
    void killAndWordJumps() {
        PromptLineBuffer b = buf("one two three");
        b.wordLeft();
        assertEquals(8, b.cursorColumn());
        b.wordLeft();
        assertEquals(4, b.cursorColumn());
        b.wordRight();
        assertEquals(8, b.cursorColumn());
        b.killToEnd();
        assertEquals("one two ", b.text());
        b.killToStart();
        assertEquals("", b.text());
    }

    @Test
    void clearAndSetPutCursorAtEnd() {
        PromptLineBuffer b = buf("abc");
        b.home();
        b.set("xy");
        assertEquals(2, b.cursorColumn());
        b.clear();
        assertEquals("", b.text());
        assertEquals(0, b.cursorColumn());
    }

    @Test
    void movementIsPerCodePointNotPerByte() {
        PromptLineBuffer b = buf("aä😀");
        b.moveLeft();
        assertEquals(2, b.cursorColumn());
        b.backspace();
        assertEquals("a😀", b.text());
        b.deleteForward();
        assertEquals("a", b.text());
    }
}
