// @file_purpose Pure editable line buffer with cursor (insert, delete, move, home/end, kill, word jump) on grapheme-cluster boundaries, terminal column math for wide/combining characters, no TTY access
// @keywords PromptLineBuffer cursor insert backspace deleteForward moveLeft moveRight home end killToEnd killToStart killWordBackward unix-word-rubout word jump grapheme cluster BreakIterator combining wide WCWidth displayColumn code point
package lynxindex;

import org.jline.utils.WCWidth;

import java.text.BreakIterator;

/**
 * Editable line with a cursor. The cursor always sits on a grapheme-cluster boundary, so moving
 * and deleting treat a base character plus its combining marks (or an emoji sequence) as one unit.
 * Positions are reported both in code points ({@link #cursorColumn()}) and in terminal columns
 * ({@link #displayColumn()}, wide CJK characters count 2, combining marks 0).
 */
public final class PromptLineBuffer {

    private final StringBuilder text = new StringBuilder();
    private int cursor = 0; // char index into text, always on a grapheme boundary

    public String text() { return text.toString(); }

    /** Cursor position in characters (code points) from line start. */
    public int cursorColumn() { return text.codePointCount(0, cursor); }

    /** Cursor position as a UTF-16 index into {@link #text()}. */
    public int cursorIndex() { return cursor; }

    /** Cursor position in terminal columns from line start (wide = 2, combining = 0). */
    public int displayColumn() { return displayWidth(text.substring(0, cursor)); }

    /** Width of the whole text in terminal columns. */
    public int displayWidth() { return displayWidth(text); }

    public int length() { return text.length(); }

    public boolean isEmpty() { return text.length() == 0; }

    /** Replace the whole content; cursor goes to the end. */
    public void set(String s) {
        text.setLength(0);
        text.append(s);
        cursor = text.length();
    }

    /** Replace the content and put the cursor at {@code index} (snapped to a grapheme boundary). */
    public void set(String s, int index) {
        text.setLength(0);
        text.append(s);
        setCursorIndex(index);
    }

    /** Moves the cursor to a UTF-16 index, clamped and snapped back to a grapheme boundary. */
    public void setCursorIndex(int index) {
        int i = Math.max(0, Math.min(index, text.length()));
        if (i == 0 || i == text.length()) {
            cursor = i;
            return;
        }
        BreakIterator it = graphemes();
        cursor = it.isBoundary(i) ? i : it.preceding(i);
    }

    public void clear() { set(""); }

    public void insert(int codePoint) {
        insert(new String(Character.toChars(codePoint)));
    }

    /** Inserts a string at the cursor; the cursor ends after it. */
    public void insert(String s) {
        if (s == null || s.isEmpty()) return;
        text.insert(cursor, s);
        setCursorIndex(cursor + s.length());
    }

    public void backspace() {
        if (cursor == 0) return;
        int prev = prevBoundary(cursor);
        text.delete(prev, cursor);
        cursor = prev;
    }

    public void deleteForward() {
        if (cursor >= text.length()) return;
        text.delete(cursor, nextBoundary(cursor));
    }

    public void moveLeft() { if (cursor > 0) cursor = prevBoundary(cursor); }

    public void moveRight() { if (cursor < text.length()) cursor = nextBoundary(cursor); }

    public void home() { cursor = 0; }

    public void end() { cursor = text.length(); }

    /** Deletes from the cursor to the end; returns the removed text. */
    public String killToEnd() {
        String k = text.substring(cursor);
        text.delete(cursor, text.length());
        return k;
    }

    /** Deletes from the line start to the cursor; returns the removed text. */
    public String killToStart() {
        String k = text.substring(0, cursor);
        text.delete(0, cursor);
        cursor = 0;
        return k;
    }

    /** Deletes the whitespace-delimited word before the cursor (Ctrl+W); returns the removed text. */
    public String killWordBackward() {
        int end = cursor;
        wordLeft();
        String k = text.substring(cursor, end);
        text.delete(cursor, end);
        return k;
    }

    public void wordLeft() {
        while (cursor > 0 && Character.isWhitespace(text.charAt(cursor - 1))) cursor--;
        while (cursor > 0 && !Character.isWhitespace(text.charAt(cursor - 1))) cursor--;
    }

    public void wordRight() {
        int n = text.length();
        while (cursor < n && !Character.isWhitespace(text.charAt(cursor))) cursor++;
        while (cursor < n && Character.isWhitespace(text.charAt(cursor))) cursor++;
    }

    private BreakIterator graphemes() {
        BreakIterator it = BreakIterator.getCharacterInstance();
        it.setText(text.toString());
        return it;
    }

    private int prevBoundary(int i) {
        int p = graphemes().preceding(i);
        return p == BreakIterator.DONE ? 0 : p;
    }

    private int nextBoundary(int i) {
        int n = graphemes().following(i);
        return n == BreakIterator.DONE ? text.length() : n;
    }

    /** Terminal columns of a plain string: wide characters 2, combining marks and controls 0. */
    public static int displayWidth(CharSequence s) {
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = Character.codePointAt(s, i);
            w += Math.max(0, WCWidth.wcwidth(cp));
            i += Character.charCount(cp);
        }
        return w;
    }
}
