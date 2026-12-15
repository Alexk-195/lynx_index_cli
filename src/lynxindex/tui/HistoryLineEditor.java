// @file_purpose TUI prompt line editor with history: wraps LineEditor with Up/Down history recall (keeping the unsent draft), Ctrl+R incremental reverse search and submit-to-history, no terminal access
// @keywords HistoryLineEditor Up Down history recall draft Ctrl+R reverse-i-search indicator submit PromptInputHistory PromptHistorySearch LineEditor acceptSearch
package lynxindex.tui;

import lynxindex.PromptHistorySearch;
import lynxindex.PromptInputHistory;

/**
 * The prompt editor plus its history (ticket 1992, epic #1990): a {@link LineEditor} for the
 * editing keys, Up/Down through a {@link PromptInputHistory} (the unsent draft comes back past
 * the newest entry) and Ctrl+R reverse search. While searching, the owner draws
 * {@link #indicator()} as the one-line prompt instead of the line.
 *
 * <p>Search keys: typed text extends the query, Backspace shortens it, Ctrl+R finds the next
 * older match, Esc or Ctrl+C cancels (the line is unchanged). Enter accepts the match and returns
 * {@link LineEditor.Result#NOT_HANDLED} so the owner submits it. Any other key accepts the match
 * into the line and is then handled as usual (e.g. Left starts editing the match).
 */
public final class HistoryLineEditor {

    private final LineEditor editor;
    private final PromptInputHistory history;
    private final PromptHistorySearch search;

    public HistoryLineEditor(LineEditor editor, PromptInputHistory history) {
        this.editor = editor;
        this.history = history;
        this.search = new PromptHistorySearch(history);
    }

    public LineEditor editor() { return editor; }

    public PromptInputHistory history() { return history; }

    public boolean isSearching() { return search.isActive(); }

    /** The one-line search indicator ({@code (reverse-i-search)`q': match}), or null when not searching. */
    public String indicator() {
        return search.isActive() ? search.indicator() : null;
    }

    /** Cursor column in {@link #indicator()} (terminal columns), or -1 when not searching. */
    public int indicatorCursorColumn() {
        if (!search.isActive()) return -1;
        String upTo = search.indicator().substring(0, search.indicatorPrefix().length() + search.matchOffset());
        return lynxindex.PromptLineBuffer.displayWidth(upTo);
    }

    /** Handles a key; Enter, Tab, view keys etc. return {@link LineEditor.Result#NOT_HANDLED}. */
    public LineEditor.Result handle(KeyEvent e) {
        if (search.isActive()) {
            switch (e.action()) {
                case CHAR -> { search.type(e.sequence()); return LineEditor.Result.CHANGED; }
                case BACKSPACE -> { search.backspace(); return LineEditor.Result.CHANGED; }
                case CTRL_R -> { search.next(); return LineEditor.Result.CHANGED; }
                case ESC, CTRL_C -> { search.cancel(); return LineEditor.Result.CHANGED; }
                default -> {
                    editor.set(search.accept());
                    if (e.action() == KeyAction.ENTER) return LineEditor.Result.NOT_HANDLED;
                    LineEditor.Result r = handle(e);
                    return r == LineEditor.Result.NOT_HANDLED || r == LineEditor.Result.NONE
                        ? LineEditor.Result.CHANGED : r;
                }
            }
        }
        switch (e.action()) {
            case UP -> {
                String prev = history.goBack(editor.text());
                if (prev == null) return LineEditor.Result.NONE;
                editor.set(prev);
                return LineEditor.Result.CHANGED;
            }
            case DOWN -> {
                String next = history.goForward();
                if (next == null) return LineEditor.Result.NONE;
                editor.set(next);
                return LineEditor.Result.CHANGED;
            }
            case CTRL_R -> {
                history.resetCursor();
                search.start(editor.text());
                return LineEditor.Result.CHANGED;
            }
            default -> {
                return editor.handle(e);
            }
        }
    }

    /** Ends a running Ctrl+R search, taking its match into the line (no-op when not searching). */
    public void acceptSearch() {
        if (search.isActive()) editor.set(search.accept());
    }

    /** Enter: returns the line, adds it to the history (persisted if file-backed) and starts a fresh line. */
    public String submit() {
        if (search.isActive()) editor.set(search.accept());
        String line = editor.text();
        history.add(line);
        editor.reset("");
        return line;
    }
}
