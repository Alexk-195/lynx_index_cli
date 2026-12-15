// @file_purpose Pure Ctrl+R incremental reverse history search of the prompt: query, current match, next-older match, accept/cancel and the one-line reverse-i-search indicator
// @keywords PromptHistorySearch Ctrl+R reverse-i-search failing reverse-i-search incremental search query match accept cancel indicator matchOffset
package lynxindex;

/**
 * Incremental reverse search over a {@link PromptInputHistory} (ticket 1992), like readline's
 * Ctrl+R. Knows nothing about the terminal: the owner feeds typed text, Backspace and repeated
 * Ctrl+R, and draws {@link #indicator()} in place of the prompt line.
 *
 * <p>Typing extends the query and searches from the current match backwards (the current match
 * is kept if it still contains the query). Ctrl+R again finds the next older match. Backspace
 * shortens the query and searches again from the newest entry. {@link #accept()} returns the
 * matched line (or the original line when nothing matched); {@link #cancel()} returns the line
 * as it was before the search started.
 */
public final class PromptHistorySearch {

    private final PromptInputHistory history;
    private boolean active;
    private String original = "";
    private final StringBuilder query = new StringBuilder();
    private int match = -1;
    private boolean failing;

    public PromptHistorySearch(PromptInputHistory history) {
        this.history = history;
    }

    public boolean isActive() { return active; }

    public String query() { return query.toString(); }

    /** True when the query has no (further) match. */
    public boolean isFailing() { return failing; }

    /** The matched entry, or null if there is none yet. */
    public String match() {
        return match < 0 ? null : history.getHistory().get(match);
    }

    /** Starts a search; {@code currentLine} is restored by {@link #cancel()}. */
    public void start(String currentLine) {
        active = true;
        original = currentLine == null ? "" : currentLine;
        query.setLength(0);
        match = -1;
        failing = false;
    }

    /** Appends typed text to the query and searches from the current match backwards. */
    public void type(String s) {
        if (!active || s == null || s.isEmpty()) return;
        query.append(s);
        int from = match >= 0 ? match : history.size() - 1;
        find(from);
    }

    /** Removes the last code point of the query and searches again from the newest entry. */
    public void backspace() {
        if (!active || query.length() == 0) return;
        query.setLength(query.offsetByCodePoints(query.length(), -1));
        match = -1;
        failing = false;
        if (query.length() > 0) find(history.size() - 1);
    }

    /** Ctrl+R while searching: the next older entry containing the query (stays on the last one). */
    public void next() {
        if (!active || query.length() == 0) return;
        int from = match >= 0 ? match - 1 : history.size() - 1;
        int i = history.searchBackward(query.toString(), from);
        if (i >= 0) {
            match = i;
            failing = false;
        } else {
            failing = true;
        }
    }

    /** Ends the search and returns the line to edit: the match, or the original line if none. */
    public String accept() {
        String r = match >= 0 ? match() : original;
        active = false;
        return r;
    }

    /** Ends the search and returns the line as it was before {@link #start(String)}. */
    public String cancel() {
        active = false;
        return original;
    }

    /** Text of {@link #indicator()} before the match. */
    public String indicatorPrefix() {
        return (failing ? "(failing reverse-i-search)`" : "(reverse-i-search)`") + oneLine(query.toString()) + "': ";
    }

    /**
     * The one-line prompt replacement while searching: {@code (reverse-i-search)`query': match}
     * (line breaks of a multi-line entry shown as spaces, so offsets stay the same).
     */
    public String indicator() {
        String m = match();
        return indicatorPrefix() + (m == null ? "" : oneLine(m));
    }

    private static String oneLine(String s) {
        return s.replace('\n', ' ').replace('\r', ' ');
    }

    /** UTF-16 offset of the query inside {@link #match()} (where the cursor goes), or 0. */
    public int matchOffset() {
        String m = match();
        if (m == null || query.length() == 0) return 0;
        return Math.max(0, m.lastIndexOf(query.toString()));
    }

    private void find(int from) {
        int i = history.searchBackward(query.toString(), from);
        if (i >= 0) {
            match = i;
            failing = false;
        } else {
            failing = true;
        }
    }
}
