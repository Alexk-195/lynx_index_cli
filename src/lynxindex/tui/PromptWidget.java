// @file_purpose Reusable one-row prompt widget of the TUI: renders a LineEditor or HistoryLineEditor line with marker, placeholder, horizontal scroll, wide-character cursor column, multi-line paste marker and Ctrl+R indicator; handles bracketed-paste events
// @keywords PromptWidget withHistory sanitizePaste MAX_PASTE_CHARS adjustScroll NEWLINE_GLYPH PromptLine bracketed-paste completion helpTopic
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The bottom prompt row of a view (ticket 1993, epic #1990): the Search command prompt (with
 * history, {@link #withHistory}) and the type-to-filter prompts of the Sources/MCP log views
 * ({@link #filter}) are both this widget.
 *
 * <p><b>Rendering</b> ({@link #render(int)}): the marker ({@code "> "}), then the line, or a dim
 * placeholder while the line is empty. A line wider than the row scrolls horizontally so the cursor
 * stays visible ({@code «}/{@code »} show hidden text on either side); the scroll position is kept
 * between frames, so the text only moves when the cursor would leave the row. The cursor column is
 * counted in terminal columns of the drawn text, so wide (CJK, emoji) characters count 2 and
 * combining marks 0, the same way JLine's {@code Display} counts. Line breaks (from a paste) are
 * drawn as a dim {@code ↵}, tabs as a space, and a {@code [+N lines]} marker at the right edge says
 * how many more lines the text has. While a Ctrl+R search runs the row shows the search indicator.
 *
 * <p><b>Paste</b>: a {@link KeyAction#PASTE} event (bracketed paste, decoded by {@link TuiApp}) is
 * inserted as one undo step after {@link #sanitizePaste} (CR/CRLF become LF, other control
 * characters and trailing line breaks are dropped). A paste never submits, whatever it contains;
 * only a typed Enter does.
 *
 * <p>Not thread-safe: use it on the TUI event-loop thread, like the view that owns it.
 */
public final class PromptWidget {

    /** Default marker in front of the line. */
    public static final String DEFAULT_MARKER = "> ";
    /** Upper bound of the text a single paste may insert (characters); the rest is dropped. */
    public static final int MAX_PASTE_CHARS = 1 << 20;

    static final String NEWLINE_GLYPH = "↵";
    static final String MORE_LEFT = "«";
    static final String MORE_RIGHT = "»";

    private static final AttributedStyle MARKER_STYLE = Text.ACCENT.bold();

    private final LineEditor editor;
    private final HistoryLineEditor history;
    private String marker = DEFAULT_MARKER;
    private String placeholder = "";
    private Consumer<String> onSubmit;
    private Consumer<String> onChange;
    private CompletionPopup popup;
    /** First text column shown (horizontal scroll), in terminal columns. */
    private int scroll;

    private PromptWidget(LineEditor editor, HistoryLineEditor history) {
        this.editor = editor;
        this.history = history;
    }

    /** A prompt with history (Up/Down, Ctrl+R): the Search command prompt. */
    public static PromptWidget withHistory(HistoryLineEditor history) {
        return new PromptWidget(history.editor(), history);
    }

    /** A prompt without history: the type-to-filter prompts. */
    public static PromptWidget filter(LineEditor editor) {
        return new PromptWidget(editor, null);
    }

    // ------------------------------------------------------------------ configuration

    /** The marker in front of the line ({@code "> "} by default). */
    public PromptWidget marker(String m) {
        this.marker = m == null ? "" : m;
        return this;
    }

    /** Dim text shown while the line is empty. */
    public PromptWidget placeholder(String p) {
        this.placeholder = p == null ? "" : p;
        return this;
    }

    /**
     * Called with the line when Enter is typed (the line is then added to the history, if any, and
     * cleared). Without a handler Enter is left to the owner ({@link LineEditor.Result#NOT_HANDLED}).
     */
    public PromptWidget onSubmit(Consumer<String> c) {
        this.onSubmit = c;
        return this;
    }

    /**
     * Turns on Tab completion with a candidate popup (ticket 2002); the owning view returns
     * {@link #overlay()} from {@link View#overlay()}.
     */
    public PromptWidget completion(Completer completer) {
        return completion(completer, null);
    }

    /**
     * Tab completion with a candidate popup that turns into a help card once a command name is
     * complete (ticket 2003).
     *
     * @param help help content by command name, or {@code null} for no help card
     */
    public PromptWidget completion(Completer completer, Function<String, CommandHelp> help) {
        this.popup = completer == null ? null : new CompletionPopup(completer, editor, help);
        return this;
    }

    /** Called with the new text after every change (live filtering). */
    public PromptWidget onChange(Consumer<String> c) {
        this.onChange = c;
        return this;
    }

    // ------------------------------------------------------------------ state

    public LineEditor editor() {
        return editor;
    }

    /** The history editor, or {@code null} for a filter prompt. */
    public HistoryLineEditor history() {
        return history;
    }

    public String text() {
        return editor.text();
    }

    public String marker() {
        return marker;
    }

    /** The completion popup, or {@code null} without completion. */
    public CompletionPopup overlay() {
        return popup;
    }

    /** The command F1 opens the Help view on (see {@link CompletionPopup#helpTopic()}), or null. */
    public String helpTopic() {
        return popup == null ? null : popup.helpTopic();
    }

    /** Closes the completion popup, if any (e.g. when the view is left). */
    public void closePopup() {
        if (popup != null) popup.close();
    }

    /** Number of line breaks in the text (the N of the {@code [+N lines]} marker). */
    public int extraLines() {
        String t = editor.text();
        int n = 0;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) == '\n') n++;
        return n;
    }

    /** Replaces the line (undoable), e.g. an action prefilled from another view. */
    public void setText(String s) {
        closePopup();
        String before = editor.text();
        editor.set(s);
        changed(before);
    }

    /** Clears the line without submitting (fresh undo history). */
    public void clear() {
        closePopup();
        String before = editor.text();
        editor.reset("");
        scroll = 0;
        changed(before);
    }

    /** Returns the line, adds it to the history (if any) and starts a fresh line. */
    public String submit() {
        closePopup();
        String before = editor.text();
        String line = history != null ? history.submit() : before;
        if (history == null) editor.reset("");
        scroll = 0;
        changed(before);
        return line;
    }

    // ------------------------------------------------------------------ input

    /**
     * Handles a key. Editing keys, history keys, pastes and (with an {@link #onSubmit} handler)
     * Enter are consumed; everything else returns {@link LineEditor.Result#NOT_HANDLED}. With
     * {@link #completion} the popup sees the key first (Tab, and Up/Down/Enter/Esc while open).
     */
    public LineEditor.Result handle(KeyEvent e) {
        String before = editor.text();
        LineEditor.Result r;
        boolean searching = history != null && history.isSearching();
        if (popup != null && !searching && e.action() != KeyAction.PASTE) {
            boolean wasOpen = popup.isOpen() || popup.card() != null;
            if (popup.handle(e) == CompletionPopup.Outcome.CONSUMED) {
                changed(before);
                return LineEditor.Result.CHANGED;
            }
            r = handleNormally(e);
            if (e.action() == KeyAction.ENTER && onSubmit != null) return r; // submit() notified
            popup.afterKey(e, r);
            changed(before);
            // closing the popup is a visible change even when the key itself did nothing
            return wasOpen && r == LineEditor.Result.NOT_HANDLED && e.action() == KeyAction.ESC
                ? LineEditor.Result.CHANGED : r;
        }
        if (popup != null) popup.close();
        if (e.action() == KeyAction.PASTE) {
            return paste(e.sequence());
        } else if (e.action() == KeyAction.ENTER && onSubmit != null) {
            onSubmit.accept(submit()); // accepts a running Ctrl+R match first
            return LineEditor.Result.CHANGED;
        } else {
            r = history != null ? history.handle(e) : editor.handle(e);
        }
        changed(before);
        return r;
    }

    private LineEditor.Result handleNormally(KeyEvent e) {
        if (e.action() == KeyAction.ENTER && onSubmit != null) {
            onSubmit.accept(submit());
            return LineEditor.Result.CHANGED;
        }
        return history != null ? history.handle(e) : editor.handle(e);
    }

    /** Inserts pasted text at the cursor as one undo step; never submits. */
    public LineEditor.Result paste(String raw) {
        String before = editor.text();
        boolean searching = history != null && history.isSearching();
        if (searching) history.acceptSearch();
        String s = sanitizePaste(raw);
        LineEditor.Result r = s.isEmpty() ? LineEditor.Result.NONE : editor.insertText(s);
        changed(before);
        return searching ? LineEditor.Result.CHANGED : r;
    }

    private void changed(String before) {
        if (onChange != null && !before.equals(editor.text())) onChange.accept(editor.text());
    }

    /**
     * Normalises pasted text: CRLF and CR become LF, other control characters (Esc, NUL, DEL, ...)
     * are dropped except Tab, trailing line breaks are removed (a copied line usually ends in one),
     * and the text is cut at {@link #MAX_PASTE_CHARS}.
     */
    public static String sanitizePaste(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_PASTE_CHARS));
        for (int i = 0; i < raw.length() && sb.length() < MAX_PASTE_CHARS; i++) {
            char c = raw.charAt(i);
            if (c == '\r') {
                sb.append('\n');
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') i++;
            } else if (c == '\n' || c == '\t' || (c >= 0x20 && c != 0x7f && !(c >= 0x80 && c < 0xa0))) {
                sb.append(c);
            }
        }
        if (sb.length() > 0 && Character.isHighSurrogate(sb.charAt(sb.length() - 1))) sb.setLength(sb.length() - 1);
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == '\n') end--;
        sb.setLength(end);
        return sb.toString();
    }

    // ------------------------------------------------------------------ rendering

    /** One grapheme cluster as drawn: its text range, what is drawn, and its columns. */
    private record Cell(int end, String shown, AttributedStyle style, int col, int width) {}

    /** Renders the prompt row at {@code width} columns; the cursor column is in terminal columns. */
    public View.PromptLine render(int width) {
        int w = Math.max(1, width);
        if (history != null && history.isSearching()) return renderSearch(w);

        AttributedStringBuilder b = new AttributedStringBuilder();
        b.style(MARKER_STYLE).append(marker);
        AttributedString markerStr = Text.fit(b.toAttributedString(), w);
        int mw = markerStr.columnLength();
        String text = editor.text();
        if (text.isEmpty()) {
            scroll = 0;
            if (popup != null) popup.wordColumn(mw);
            AttributedString line = new AttributedStringBuilder().append(markerStr)
                .style(Text.DIM).append(placeholder).toAttributedString();
            return new View.PromptLine(Text.fit(line, w), Math.min(mw, w - 1));
        }

        List<Cell> cells = cells(text);
        int total = cells.isEmpty() ? 0 : cells.get(cells.size() - 1).col() + cells.get(cells.size() - 1).width();
        int cursorIdx = editor.cursorIndex();
        int cursorCol = 0;
        for (Cell c : cells) {
            if (c.end() <= cursorIdx) cursorCol = c.col() + c.width();
            else break;
        }

        int n = extraLines();
        String more = n == 0 ? "" : " [+" + n + (n == 1 ? " line]" : " lines]");
        int avail = w - mw - Text.width(more);
        if (avail < 8 && !more.isEmpty()) { // too narrow for the marker: drop it, keep the text
            more = "";
            avail = w - mw;
        }
        avail = Math.max(1, avail);

        int left;   // columns reserved for the « indicator
        int right;  // columns reserved for the » indicator
        int inner;  // columns of text shown
        if (total + 1 <= avail) {
            scroll = 0;
            left = 0;
            right = 0;
            inner = avail;
        } else {
            right = avail >= 3 ? 1 : 0;
            inner = avail - right;
            scroll = adjustScroll(scroll, cursorCol, total, inner);
            left = 0;
            if (scroll > 0 && avail >= 3) {
                left = 1;
                inner = avail - left - right;
                scroll = adjustScroll(scroll, cursorCol, total, inner);
                if (scroll == 0) {
                    left = 0;
                    inner = avail - right;
                }
            }
            if (right > 0 && scroll + inner >= total + 1) { // nothing hidden on the right
                right = 0;
                inner++;
            }
        }

        AttributedStringBuilder row = new AttributedStringBuilder().append(markerStr);
        if (left > 0) row.style(Text.DIM).append(MORE_LEFT);
        int from = scroll;
        int to = scroll + inner;
        int drawn = 0;
        for (Cell c : cells) {
            int cs = c.col();
            int ce = cs + c.width();
            if (cs < from) continue; // before the window, or a wide cell cut by its left edge
            if (ce > to) break;
            if (cs > from + drawn) {
                row.style(AttributedStyle.DEFAULT).append(" ".repeat(cs - from - drawn)); // cut wide cell
                drawn = cs - from;
            }
            row.style(c.style()).append(c.shown());
            drawn += c.width();
        }
        int pad = inner - drawn;
        if (right > 0 || !more.isEmpty()) {
            if (pad > 0) row.style(AttributedStyle.DEFAULT).append(" ".repeat(pad));
            if (right > 0) row.style(Text.DIM).append(MORE_RIGHT);
            if (!more.isEmpty()) row.style(Text.DIM).append(more);
        }
        int cursor = mw + left + (cursorCol - scroll);
        if (popup != null && popup.isOpen()) {
            int wordIdx = popup.completion().start();
            int wordCol = 0;
            for (Cell c : cells) {
                if (c.end() <= wordIdx) wordCol = c.col() + c.width();
                else break;
            }
            popup.wordColumn(mw + left + Math.max(0, wordCol - scroll));
        }
        return new View.PromptLine(Text.fit(row.toAttributedString(), w), Math.max(0, Math.min(cursor, w - 1)));
    }

    /** Smallest move of {@code s} that keeps the cursor inside the window, with a small margin. */
    static int adjustScroll(int s, int cursorCol, int total, int inner) {
        int iw = Math.max(1, inner);
        int margin = Math.min(4, Math.max(0, (iw - 1) / 3));
        if (cursorCol < s + margin) s = cursorCol - margin;
        if (cursorCol > s + iw - 1 - margin) s = cursorCol - (iw - 1 - margin);
        return Math.max(0, Math.min(s, Math.max(0, total + 1 - iw)));
    }

    private View.PromptLine renderSearch(int w) {
        String ind = history.indicator();
        AttributedString line = new AttributedStringBuilder().style(Text.CYAN).append(ind).toAttributedString();
        return new View.PromptLine(Text.fit(line, w), Math.max(0, Math.min(history.indicatorCursorColumn(), w - 1)));
    }

    /** Splits the text into grapheme clusters with their drawn form and column positions. */
    private static List<Cell> cells(String text) {
        List<Cell> out = new ArrayList<>();
        BreakIterator it = BreakIterator.getCharacterInstance();
        it.setText(text);
        int col = 0;
        int start = it.first();
        for (int end = it.next(); end != BreakIterator.DONE; start = end, end = it.next()) {
            String g = text.substring(start, end);
            String shown;
            AttributedStyle style = AttributedStyle.DEFAULT;
            if (g.equals("\n") || g.equals("\r\n") || g.equals("\r")) {
                shown = NEWLINE_GLYPH;
                style = Text.DIM;
            } else if (g.equals("\t")) {
                shown = " ";
            } else if (g.length() == 1 && Character.isISOControl(g.charAt(0))) {
                shown = "?";
                style = Text.DIM;
            } else {
                shown = g;
            }
            int width = new AttributedString(shown).columnLength();
            out.add(new Cell(end, shown, style, col, width));
            col += width;
        }
        return out;
    }
}
