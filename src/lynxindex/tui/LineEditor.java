// @file_purpose Pure prompt line editor of the TUI: applies EditAction/KeyEvent to a PromptLineBuffer with kill buffer, undo stack, fast double-Esc clear and Esc+digit view-key passthrough on an injectable clock, no terminal access
// @keywords LineEditor kill buffer yank undo stack coalesce double Esc clear doubleEscMs keyTimeoutMs Esc+digit view key clock LongSupplier Result CHANGED MOVED NONE NOT_HANDLED
package lynxindex.tui;

import lynxindex.PromptLineBuffer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/**
 * The editing model of the bottom prompt (ticket 1991, epic #1990), independent of the terminal so
 * it can be unit-tested and reused by the Search prompt and the Sources/MCP-log filter prompts.
 *
 * <p>Esc handling: a single Esc does not edit and is returned as {@link Result#NOT_HANDLED} (an
 * overlay may use it to close); a second Esc within {@code doubleEscMs} clears the line. A digit
 * arriving within {@code keyTimeoutMs} after an Esc is the tail of an Esc+digit view key (the key
 * map binds the configured ones as Alt+digit), so it is not inserted but returned as
 * {@link Result#NOT_HANDLED}.
 *
 * <p>Undo: every change records the previous state; a run of typed characters (or of Backspaces,
 * or of Deletes) is one undo step. Kills fill the kill buffer; consecutive kills accumulate
 * (Ctrl+K appends, Ctrl+U/Ctrl+W prepend), like readline.
 */
public final class LineEditor {

    /** Default window for the double-Esc line clear, in ms. */
    public static final long DEFAULT_DOUBLE_ESC_MS = 400;
    /** Maximum undo steps kept. */
    public static final int UNDO_LIMIT = 200;

    /** What a key did. */
    public enum Result {
        /** The text changed (repaint, update completions). */
        CHANGED,
        /** Only the cursor moved. */
        MOVED,
        /** An editing key with no effect (e.g. Backspace at line start). */
        NONE,
        /** Not an editing key here; the owner of the editor handles it. */
        NOT_HANDLED
    }

    private enum Group { NONE, INSERT, BACKSPACE, DELETE }

    private record Snapshot(String text, int cursor) {}

    private final PromptLineBuffer buf = new PromptLineBuffer();
    private final Deque<Snapshot> undo = new ArrayDeque<>();
    private final long doubleEscMs;
    private final long keyTimeoutMs;
    private final LongSupplier clockMs;

    private String killBuffer = "";
    private boolean lastWasKill = false;
    private Group lastGroup = Group.NONE;
    private boolean escPending = false;
    private long escAt = 0;

    /** Default timings on the system clock. */
    public LineEditor() {
        this(DEFAULT_DOUBLE_ESC_MS, KeyBindings.DEFAULT_KEY_TIMEOUT_MS, () -> System.nanoTime() / 1_000_000L);
    }

    /**
     * @param doubleEscMs  a second Esc within this time clears the line
     * @param keyTimeoutMs a digit within this time after Esc is a view key, not text
     * @param clockMs      monotonic clock in ms (tests inject a fake one)
     */
    public LineEditor(long doubleEscMs, long keyTimeoutMs, LongSupplier clockMs) {
        this.doubleEscMs = doubleEscMs;
        this.keyTimeoutMs = keyTimeoutMs;
        this.clockMs = clockMs;
    }

    // ------------------------------------------------------------------ state

    public String text() { return buf.text(); }

    /** Cursor as a UTF-16 index into {@link #text()}. */
    public int cursorIndex() { return buf.cursorIndex(); }

    /** Cursor in terminal columns (wide characters 2, combining marks 0). */
    public int displayColumn() { return buf.displayColumn(); }

    public String killBuffer() { return killBuffer; }

    public boolean canUndo() { return !undo.isEmpty(); }

    /** Replaces the line (e.g. a history entry); undoable, cursor at the end. */
    public void set(String s) {
        String t = s == null ? "" : s;
        if (!t.equals(buf.text())) pushUndo();
        buf.set(t);
        breakGroups();
    }

    /** Replaces the line and puts the cursor at UTF-16 index {@code cursor} (a completion); undoable. */
    public void set(String s, int cursor) {
        String t = s == null ? "" : s;
        if (!t.equals(buf.text())) pushUndo();
        buf.set(t, cursor);
        breakGroups();
    }

    /** Starts a fresh line: text replaced, undo history and Esc state dropped (kill buffer kept). */
    public void reset(String s) {
        buf.set(s == null ? "" : s);
        undo.clear();
        breakGroups();
        escPending = false;
    }

    // ------------------------------------------------------------------ input

    /** Handles a decoded key; see {@link EditAction#of(KeyAction)} for which keys edit. */
    public Result handle(KeyEvent e) {
        EditAction a = EditAction.of(e.action());
        long now = clockMs.getAsLong();
        if (a != EditAction.ESC && escPending) {
            escPending = false;
            if (a == EditAction.INSERT && isDigit(e.sequence()) && now - escAt <= keyTimeoutMs) {
                return Result.NOT_HANDLED; // Esc+digit view key, not text
            }
        }
        if (a == null) {
            escPending = false;
            return Result.NOT_HANDLED;
        }
        if (a == EditAction.ESC) return esc(now);
        return apply(a, e.sequence());
    }

    /**
     * Applies an editing action. {@code text} is the text for {@link EditAction#INSERT} (ignored
     * otherwise). {@link EditAction#ESC} uses the clock like {@link #handle(KeyEvent)}.
     */
    public Result apply(EditAction a, String text) {
        if (a == EditAction.ESC) return esc(clockMs.getAsLong());
        escPending = false;
        boolean kill = a == EditAction.KILL_TO_END || a == EditAction.KILL_TO_START || a == EditAction.KILL_WORD_BACK;
        boolean wasKill = lastWasKill;
        if (!kill) lastWasKill = false;
        return switch (a) {
            case INSERT -> text == null || text.isEmpty() ? Result.NONE : mutate(Group.INSERT, () -> buf.insert(text));
            case LEFT -> move(buf::moveLeft);
            case RIGHT -> move(buf::moveRight);
            case LINE_START -> move(buf::home);
            case LINE_END -> move(buf::end);
            case WORD_LEFT -> move(buf::wordLeft);
            case WORD_RIGHT -> move(buf::wordRight);
            case BACKSPACE -> mutate(Group.BACKSPACE, buf::backspace);
            case DELETE -> mutate(Group.DELETE, buf::deleteForward);
            case KILL_TO_END -> kill(wasKill, true, buf::killToEnd);
            case KILL_TO_START -> kill(wasKill, false, buf::killToStart);
            case KILL_WORD_BACK -> kill(wasKill, false, buf::killWordBackward);
            case YANK -> killBuffer.isEmpty() ? Result.NONE : mutate(Group.NONE, () -> buf.insert(killBuffer));
            case UNDO -> undo();
            case ESC -> throw new AssertionError();
        };
    }

    /** Inserts text as one undo step (e.g. a paste); same as {@code apply(INSERT, s)} but never coalesced. */
    public Result insertText(String s) {
        breakGroups();
        Result r = apply(EditAction.INSERT, s);
        breakGroups();
        return r;
    }

    // ------------------------------------------------------------------ actions

    private Result esc(long now) {
        lastWasKill = false;
        if (escPending && now - escAt <= doubleEscMs) {
            escPending = false;
            if (buf.isEmpty()) return Result.NONE;
            pushUndo();
            buf.clear();
            breakGroups();
            return Result.CHANGED;
        }
        escPending = true;
        escAt = now;
        return Result.NOT_HANDLED;
    }

    private Result move(Runnable op) {
        int before = buf.cursorIndex();
        op.run();
        breakGroups();
        return before == buf.cursorIndex() ? Result.NONE : Result.MOVED;
    }

    private Result mutate(Group g, Runnable op) {
        String before = buf.text();
        int cursor = buf.cursorIndex();
        op.run();
        if (buf.text().equals(before)) {
            lastGroup = Group.NONE;
            return cursor == buf.cursorIndex() ? Result.NONE : Result.MOVED;
        }
        if (g == Group.NONE || g != lastGroup) pushUndo(new Snapshot(before, cursor));
        lastGroup = g;
        return Result.CHANGED;
    }

    private Result kill(boolean accumulate, boolean forward, java.util.function.Supplier<String> op) {
        String before = buf.text();
        int cursor = buf.cursorIndex();
        String killed = op.get();
        lastGroup = Group.NONE;
        if (killed.isEmpty()) {
            lastWasKill = accumulate; // an empty kill does not break a kill run
            return Result.NONE;
        }
        pushUndo(new Snapshot(before, cursor));
        if (accumulate) killBuffer = forward ? killBuffer + killed : killed + killBuffer;
        else killBuffer = killed;
        lastWasKill = true;
        return Result.CHANGED;
    }

    private Result undo() {
        breakGroups();
        Snapshot s = undo.pollFirst();
        if (s == null) return Result.NONE;
        buf.set(s.text(), s.cursor());
        return Result.CHANGED;
    }

    private void pushUndo() {
        pushUndo(new Snapshot(buf.text(), buf.cursorIndex()));
    }

    private void pushUndo(Snapshot s) {
        undo.addFirst(s);
        while (undo.size() > UNDO_LIMIT) undo.removeLast();
    }

    private void breakGroups() {
        lastGroup = Group.NONE;
        lastWasKill = false;
    }

    private static boolean isDigit(String s) {
        return s != null && s.length() == 1 && s.charAt(0) >= '0' && s.charAt(0) <= '9';
    }
}
