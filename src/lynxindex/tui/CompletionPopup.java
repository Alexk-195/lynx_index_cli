// @file_purpose Tab-completion candidate popup of the TUI prompt: floating list above the prompt (max 8 rows, scrolls with the selection, one-line descriptions, selected row highlighted, hidden below 40x10) plus its key logic over a LineEditor and CompletionCycler
// @keywords CompletionPopup HelpCard helpTopic PgUp PgDn F1 MAX_ROWS MIN_CONTENT_ROWS wordColumn refilter
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * The completion popup of the prompt (ticket 2002, epic #2000). It is both the {@link Overlay} the
 * view hands to the {@link ViewManager} and the key logic the {@link PromptWidget} runs before its
 * editor sees a key.
 *
 * <p><b>Keys</b> ({@link #handle}):
 * <ul>
 *   <li>Tab: completes through the {@link CompletionCycler} (unique candidate inserted, else the
 *       common prefix, then cycling). Several candidates open the popup; a unique insert closes it.</li>
 *   <li>While open: Tab and Down select the next candidate, Up the previous one (each inserts it into
 *       the line); Enter accepts the selection (closes, nothing is submitted; without a selection the
 *       popup closes and Enter is processed normally); one Esc closes (the editor still sees it, so a
 *       fast second Esc clears the line); typed characters, Backspace and Delete edit the line and
 *       filter the list (it closes when nothing matches or the cursor leaves the word); any other key
 *       closes the popup and is processed normally. Shift+Tab is unused.</li>
 * </ul>
 *
 * <p><b>Drawing</b> ({@link #render}): a box with the candidates (at most {@link #MAX_ROWS} rows, fewer
 * on a short terminal), each with a dim one-line description; the selected row is highlighted and
 * the list scrolls to keep it visible. The box is left-aligned with the completed word (the owner
 * sets {@link #wordColumn(int)} while drawing the prompt). Nothing is drawn below a 40x10 terminal
 * ({@link #MIN_WIDTH} columns, {@link #MIN_CONTENT_ROWS} content rows above a prompt), and keys then
 * behave as if the popup were closed, except Tab (which still completes and cycles).
 *
 * <p><b>Help card</b> (ticket 2003, with a help lookup, {@link #CompletionPopup(Completer, LineEditor,
 * Function)}): once the line's first word is a complete command name and the cursor sits right after
 * it, the popup turns into that command's {@link HelpCard}. It opens after Tab inserted the command
 * (or found nothing more to complete there), after Enter accepted a command candidate, and when a
 * space is typed after a command name typed in full. It is transient: it closes on Esc, on submit,
 * on Up/Down (history), when a candidate list opens, and when the cursor leaves the command word
 * (moves into an argument, or the word changes). While it is open and drawn in full, PgUp/PgDn
 * scroll it instead of the output pane. {@link #helpTopic()} names the command for F1.
 *
 * <p><b>Arguments</b> (ticket 2004): an open card stays open while the cursor is in the arguments of
 * its command and highlights the argument under the cursor ({@link CommandHelp#activeAt}), showing
 * its description, default and allowed values. After an option that takes enumerated values or a
 * source name ({@code find_files --source }), typing the space (or Tab completing the option) opens
 * the list of those values; the list is drawn instead of the card and the card returns when it
 * closes.
 *
 * <p>Not thread-safe: TUI event-loop thread only.
 */
public final class CompletionPopup implements Overlay {

    /** Most candidate rows shown at once. */
    public static final int MAX_ROWS = 8;
    /** Narrowest terminal (columns) the popup is drawn on. */
    public static final int MIN_WIDTH = TuiApp.MIN_COLUMNS;
    /** Fewest content rows the popup is drawn in: a {@value TuiApp#MIN_ROWS}-row terminal with a prompt. */
    public static final int MIN_CONTENT_ROWS = TuiApp.MIN_ROWS - ViewManager.FIXED_ROWS - ViewManager.PROMPT_ROWS;
    /** Widest box interior (columns). */
    static final int MAX_INNER = 76;
    /** Description columns kept before the group column is dropped (ticket 2042). */
    static final int MIN_DESC = 20;

    /** What {@link #handle} did with a key. */
    public enum Outcome {
        /** The key was used up (line and popup updated). */
        CONSUMED,
        /** Process the key normally, then call {@link #afterKey}. */
        PASS
    }

    private final Completer completer;
    private final CompletionCycler cycler;
    private final LineEditor editor;
    private final Function<String, CommandHelp> help;

    private Completer.Completion shown;
    private HelpCard card;
    private int selected = -1;
    private int top;
    private int wordColumn;
    /** False when the last frame was too small to draw the popup. */
    private boolean fits = true;
    private int lastBoxWidth;
    private int lastMaxWidth;

    public CompletionPopup(Completer completer, LineEditor editor) {
        this(completer, editor, null);
    }

    /**
     * @param help help content by command name (null for unknown names); {@code null} = no help card
     */
    public CompletionPopup(Completer completer, LineEditor editor, Function<String, CommandHelp> help) {
        this.completer = Objects.requireNonNull(completer, "completer");
        this.cycler = new CompletionCycler(completer);
        this.editor = Objects.requireNonNull(editor, "editor");
        this.help = help;
    }

    // ------------------------------------------------------------------ state

    /** True while the popup has candidates to show. */
    public boolean isOpen() {
        return shown != null;
    }

    /** True when open and the last frame was large enough to draw it. */
    public boolean isVisible() {
        return shown != null && fits;
    }

    /** The candidates shown, or null when closed. */
    public Completer.Completion completion() {
        return shown;
    }

    /** Index of the selected candidate, or -1 (none selected yet / closed). */
    public int selectedIndex() {
        return shown == null ? -1 : selected;
    }

    /** First candidate row shown (scroll position). */
    public int firstRow() {
        return top;
    }

    /** The open help card, or null. */
    public HelpCard card() {
        return card;
    }

    /** True while the help card is open (and no candidate list is). */
    public boolean isCardOpen() {
        return card != null && shown == null;
    }

    /**
     * The command for F1: the help card's command when it is open, else the line's first word when
     * it is a known command (with the cursor anywhere on the line), else null.
     */
    public String helpTopic() {
        if (card != null) return card.help().name();
        if (help == null) return null;
        String w = firstWord(editor.text());
        CommandHelp h = w.isEmpty() ? null : help.apply(w);
        return h == null ? null : h.name();
    }

    /** Closes the popup and the help card and forgets the Tab cycle. */
    public void close() {
        closeList();
        card = null;
    }

    /** Closes the candidate list (the help card may stay). */
    private void closeList() {
        shown = null;
        selected = -1;
        top = 0;
        cycler.reset();
    }

    /** Screen column of the completed word's first character (set by the prompt while drawing). */
    public void wordColumn(int col) {
        this.wordColumn = Math.max(0, col);
    }

    // ------------------------------------------------------------------ keys

    /** Runs before the editor sees {@code e}. */
    public Outcome handle(KeyEvent e) {
        if (card != null && shown == null) {
            switch (e.action()) {
                case PAGE_UP, PAGE_DOWN -> {
                    if (card.isCollapsed()) return Outcome.PASS;
                    if (e.action() == KeyAction.PAGE_DOWN) card.pageDown();
                    else card.pageUp();
                    return Outcome.CONSUMED;
                }
                case ESC, ENTER, UP, DOWN -> card = null; // Esc/Enter/history then run as usual
                default -> { }
            }
        }
        switch (e.action()) {
            case TAB -> {
                tab();
                return Outcome.CONSUMED;
            }
            case DOWN, UP -> {
                if (!isVisible()) {
                    close();
                    return Outcome.PASS; // history
                }
                move(e.action() == KeyAction.DOWN);
                return Outcome.CONSUMED;
            }
            case ENTER -> {
                if (!isOpen()) return Outcome.PASS;
                boolean accept = isVisible() && selected >= 0;
                closeList();
                if (accept) {
                    openCardAtCommand();
                    valueList();
                }
                return accept ? Outcome.CONSUMED : Outcome.PASS;
            }
            case ESC -> {
                close(); // the editor still gets the Esc: a fast second one clears the line
                return Outcome.PASS;
            }
            default -> {
                return Outcome.PASS;
            }
        }
    }

    /** Runs after the editor processed a key that {@link #handle} passed on. */
    public void afterKey(KeyEvent e, LineEditor.Result r) {
        if (shown == null) {
            afterKeyCard(e);
            return;
        }
        boolean filtering = switch (e.action()) {
            case CHAR, BACKSPACE, DELETE -> r != LineEditor.Result.NOT_HANDLED;
            default -> false;
        };
        if (filtering) refilter();
        else closeList();
        afterKeyCard(e);
    }

    /**
     * Help card upkeep after a key the editor processed: open on a typed space after the command,
     * close when the cursor left the command's line, and list the values of the option just typed.
     */
    private void afterKeyCard(KeyEvent e) {
        boolean space = e.action() == KeyAction.CHAR && " ".equals(e.sequence());
        if (help != null) {
            if (card != null && !onCommandLine(card.help().name())) card = null;
            if (card == null && shown == null && space) openCardAtCommand();
        }
        if (shown == null && space) valueList();
    }

    /**
     * After an option that takes values ({@code --source }, {@code --type }, a boolean) the popup lists
     * them (ticket 2004). Only enumerated values and source names; paths and free text wait for Tab.
     */
    private void valueList() {
        String line = editor.text();
        int cursor = editor.cursorIndex();
        String before = line.substring(0, cursor).stripTrailing();
        int ws = Math.max(before.lastIndexOf(' '), before.lastIndexOf('\t'));
        if (!before.substring(ws + 1).startsWith("--") || cursor == before.length()) return;
        Completer.Completion c = completer.complete(line, cursor);
        if (c.isEmpty() || c.start() != cursor) return;
        for (Completer.Candidate cand : c.candidates()) {
            if (cand.kind() != Completer.Kind.VALUE && cand.kind() != Completer.Kind.SOURCE) return;
        }
        open(c, -1);
    }

    /** Opens the help card when the cursor sits right after a complete command name (first word). */
    private void openCardAtCommand() {
        if (help == null) return;
        String line = editor.text();
        String w = firstWord(line);
        if (w.isEmpty()) return;
        CommandHelp h = help.apply(w);
        if (h == null || !atCommand(h.name())) return;
        int end = firstWordEnd(line);
        if (editor.cursorIndex() <= end) return; // still inside the word: not complete yet
        if (card == null || !card.help().name().equals(h.name())) card = new HelpCard(h);
    }

    /**
     * True when the line's first word is {@code name} (case-insensitive) and the cursor is at or
     * after its start, in the word or in the arguments. The open card follows the cursor through
     * them (ticket 2004).
     */
    private boolean onCommandLine(String name) {
        String line = editor.text();
        return firstWord(line).equalsIgnoreCase(name) && editor.cursorIndex() >= firstWordStart(line);
    }

    /** True when {@link #onCommandLine} holds and the cursor is in the word or the blanks right after it. */
    private boolean atCommand(String name) {
        if (!onCommandLine(name)) return false;
        String line = editor.text();
        for (int i = firstWordEnd(line); i < editor.cursorIndex(); i++) {
            if (!Character.isWhitespace(line.charAt(i))) return false;
        }
        return true;
    }

    /** Highlights the argument under the cursor; the card scrolls to it once the cursor is past the command's blanks. */
    private void syncActive() {
        card.setActive(card.help().activeAt(editor.text(), editor.cursorIndex()),
            !atCommand(card.help().name()));
    }

    private static int firstWordStart(String line) {
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
        return i;
    }

    private static int firstWordEnd(String line) {
        int i = firstWordStart(line);
        while (i < line.length() && !Character.isWhitespace(line.charAt(i))) i++;
        return i;
    }

    static String firstWord(String line) {
        return line.substring(firstWordStart(line), firstWordEnd(line));
    }

    private void tab() {
        String line = editor.text();
        int cursor = editor.cursorIndex();
        CompletionCycler.Edit ed = cycler.tab(line, cursor);
        apply(ed);
        if (cycler.isCycling()) {
            open(cycler.completion(), cycler.selectedIndex());
        } else {
            closeList();
            openCardAtCommand();
            valueList();
        }
    }

    /** Down/Up with the popup open: select the next/previous candidate and insert it. */
    private void move(boolean forward) {
        if (!cycler.isCyclingAt(editor.text(), editor.cursorIndex())) {
            // the list was refiltered by typing: start the cycle (common prefix) first
            tab();
            if (!isOpen()) return;
        }
        CompletionCycler.Edit ed = forward ? cycler.tab(editor.text(), editor.cursorIndex())
            : cycler.backTab(editor.text(), editor.cursorIndex());
        apply(ed);
        if (cycler.isCycling()) open(cycler.completion(), cycler.selectedIndex());
        else closeList();
    }

    private void apply(CompletionCycler.Edit ed) {
        if (!ed.line().equals(editor.text()) || ed.cursor() != editor.cursorIndex()) {
            editor.set(ed.line(), ed.cursor());
        }
    }

    private void open(Completer.Completion c, int sel) {
        shown = c; // the list is drawn instead of the help card, which stays and returns when it closes
        selected = sel;
        scrollToSelection(Math.min(MAX_ROWS, c.candidates().size()));
    }

    /** Typing while open: recompute the candidates for the word at the cursor. */
    private void refilter() {
        Completer.Completion before = shown;
        Completer.Completion c = completer.complete(editor.text(), editor.cursorIndex());
        cycler.reset();
        if (c.isEmpty() || c.start() != before.start()) {
            closeList();
            return;
        }
        shown = c;
        selected = -1;
        top = 0;
    }

    private void scrollToSelection(int rows) {
        int n = shown == null ? 0 : shown.candidates().size();
        int r = Math.max(1, rows);
        if (selected >= 0) {
            if (selected < top) top = selected;
            if (selected >= top + r) top = selected - r + 1;
        }
        top = Math.max(0, Math.min(top, n - r));
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public List<AttributedString> render(int maxWidth, int maxHeight) {
        if (shown == null && card != null) {
            syncActive();
            return card.render(maxWidth, maxHeight);
        }
        if (shown != null && card != null) syncActive();
        fits = maxWidth >= MIN_WIDTH && maxHeight >= MIN_CONTENT_ROWS;
        if (shown == null || !fits) return List.of();
        List<Completer.Candidate> cands = shown.candidates();
        int n = cands.size();
        int rows = Math.min(Math.min(MAX_ROWS, n), maxHeight - 2);
        int limit = Math.min(maxWidth - 4, MAX_INNER);
        if (rows < 1 || limit < 1) return List.of();
        scrollToSelection(rows);

        int maxText = 0;
        int maxDesc = 0;
        int maxGroup = 0;
        for (Completer.Candidate c : cands) {
            maxGroup = Math.max(maxGroup, Text.width(c.group()));
            maxText = Math.max(maxText, Text.width(c.text()));
            maxDesc = Math.max(maxDesc, Text.width(Text.oneLine(c.description())));
        }
        int textW = Math.max(1, Math.min(maxText, limit));
        // Ticket 2042: the command group is a dim column between name and description; it is dropped
        // (never the description) when fewer than MIN_DESC columns would be left for the description.
        int groupW = maxGroup;
        if (groupW > 0 && limit - textW - 2 - (groupW + 2) < Math.min(maxDesc, MIN_DESC)) groupW = 0;
        int descRoom = limit - textW - 2 - (groupW > 0 ? groupW + 2 : 0);
        int descW = descRoom >= 4 ? Math.min(maxDesc, descRoom) : 0;
        String title = selected >= 0 ? (selected + 1) + "/" + n : n + (n == 1 ? " match" : " matches");
        int inner = textW + (groupW > 0 ? 2 + groupW : 0) + (descW > 0 ? 2 + descW : 0);
        inner = Math.max(inner, Math.min(limit, Text.width(title) + 2));

        List<AttributedString> body = new ArrayList<>(rows);
        for (int i = top; i < top + rows; i++) {
            Completer.Candidate c = cands.get(i);
            boolean sel = i == selected;
            AttributedStringBuilder b = new AttributedStringBuilder();
            String t = Text.ellipsize(c.text(), textW);
            b.style(sel ? Text.SELECTED : Text.BOX).append(t).append(" ".repeat(Math.max(0, textW - Text.width(t))));
            if (groupW > 0) {
                String g = Text.ellipsize(c.group(), groupW);
                b.style(sel ? Text.SELECTED : Text.BOX).append("  ");
                b.style(sel ? Text.SELECTED : Text.BOX_DIM).append(g).append(" ".repeat(Math.max(0, groupW - Text.width(g))));
            }
            if (descW > 0) {
                String d = Text.ellipsize(Text.oneLine(c.description()), descW);
                b.style(sel ? Text.SELECTED : Text.BOX).append("  ");
                b.style(sel ? Text.SELECTED : Text.BOX_DIM).append(d);
            }
            body.add(Text.pad(b.toAttributedString(), inner, sel ? Text.SELECTED : Text.BOX));
        }
        List<AttributedString> box = Text.box(title, body, inner);
        lastBoxWidth = inner + 4;
        lastMaxWidth = maxWidth;
        return box;
    }

    /** The box's left border sits two columns left of the word, so the candidates line up with it. */
    @Override
    public int anchorColumn() {
        if (shown == null && card != null) return card.anchorColumn();
        int col = wordColumn - 2;
        return Math.max(0, Math.min(col, lastMaxWidth - lastBoxWidth));
    }
}
