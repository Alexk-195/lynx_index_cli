// @file_purpose Pure Tab/Shift+Tab state machine over the Completer: first Tab inserts the unique candidate or the common prefix, repeated Tab cycles through the candidates, any other edit resets; no terminal access
// @keywords CompletionCycler backTab selectedIndex isCycling tab-cycle shift-tab producedLine
package lynxindex.tui;

import java.util.Objects;

/**
 * Tab behaviour of the prompt (ticket 2001), on top of {@link Completer}:
 * <ul>
 *   <li>one candidate: Tab inserts it (a completed word ends with a space);</li>
 *   <li>several: the first Tab inserts their common prefix if that extends the word; every further
 *       Tab (line and cursor unchanged since the last Tab) replaces the word with the next candidate,
 *       wrapping around; {@link #backTab} cycles backwards;</li>
 *   <li>no candidate: nothing changes.</li>
 * </ul>
 * Any other change of the line ends the cycle; the owner may also call {@link #reset()} on every
 * non-Tab key. Text right of the cursor is kept. The popup (#2002) reads {@link #completion()} and
 * {@link #selectedIndex()}.
 */
public final class CompletionCycler {

    /** Line and cursor after a Tab. */
    public record Edit(String line, int cursor) {}

    private final Completer completer;

    private Completer.Completion completion;
    private String head;
    private String tail;
    private String producedLine;
    private int producedCursor = -1;
    private int index = -1;

    public CompletionCycler(Completer completer) {
        this.completer = Objects.requireNonNull(completer, "completer");
    }

    /** Tab: complete, or cycle forward when the previous Tab produced this exact line and cursor. */
    public Edit tab(String line, int cursor) {
        return step(line, cursor, +1);
    }

    /** Shift+Tab: like {@link #tab}, but cycles backwards. */
    public Edit backTab(String line, int cursor) {
        return step(line, cursor, -1);
    }

    /** Forgets the current cycle (call on any non-Tab key). */
    public void reset() {
        completion = null;
        head = tail = producedLine = null;
        producedCursor = -1;
        index = -1;
    }

    /** True while repeated Tabs cycle through several candidates. */
    public boolean isCycling() { return completion != null; }

    /** True when the next Tab on this line and cursor cycles (instead of completing afresh). */
    public boolean isCyclingAt(String line, int cursor) {
        return completion != null && Objects.equals(line, producedLine) && cursor == producedCursor;
    }

    /** Candidates of the running cycle, or null when there is none. */
    public Completer.Completion completion() { return completion; }

    /** Index of the candidate currently inserted, or -1 (common prefix only / no cycle). */
    public int selectedIndex() { return index; }

    private Edit step(String line, int cursor, int dir) {
        if (line == null) line = "";
        if (completion != null && line.equals(producedLine) && cursor == producedCursor) {
            int n = completion.candidates().size();
            index = index < 0 ? (dir > 0 ? 0 : n - 1) : Math.floorMod(index + dir, n);
            return produce(completion.candidates().get(index).insert());
        }
        reset();
        Completer.Completion c = completer.complete(line, cursor);
        if (c.isEmpty()) return new Edit(line, cursor);
        head = line.substring(0, c.start());
        tail = line.substring(c.end());
        if (c.candidates().size() == 1) {
            Edit e = new Edit(head + c.candidates().get(0).insert() + tail,
                head.length() + c.candidates().get(0).insert().length());
            reset();
            return e;
        }
        completion = c;
        String word = c.word(line);
        String prefix = c.commonPrefix();
        String insert = prefix.length() >= word.length() ? prefix : word;
        return produce(insert);
    }

    private Edit produce(String insert) {
        producedLine = head + insert + tail;
        producedCursor = head.length() + insert.length();
        return new Edit(producedLine, producedCursor);
    }
}
