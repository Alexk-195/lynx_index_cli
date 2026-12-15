// @file_purpose Help card overlay of the TUI prompt: a bordered box above the prompt with the usage line, description, arguments (type, default, required), examples and extended help of the command being typed; capped at 40% of the pane, scrolled with PgUp/PgDn, collapsed to one usage line below 80x24
// @keywords HelpCard HEIGHT_FRACTION COLLAPSE_COLUMNS COLLAPSE_ROWS PgUp PgDn collapsed usage examples overlay help card
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The help card of a command (ticket 2003, epic #2000): the {@link CompletionPopup} turns into it
 * once a command name is complete. It is an {@link Overlay}, so it covers the bottom of the output
 * pane and never becomes part of the scrollback.
 *
 * <p>Layout ({@link #render}):
 * <ul>
 *   <li>Full card: a box at most {@link #MAX_WIDTH} columns wide and at most {@link #HEIGHT_FRACTION}
 *       of the pane high (borders included, at least 3 rows), with the lines of {@link #lines}. When
 *       they do not fit, the title shows the visible range and {@link #pageDown()} /
 *       {@link #pageUp()} scroll.</li>
 *   <li>Collapsed: below {@value #COLLAPSE_COLUMNS}x{@value #COLLAPSE_ROWS} (terminal columns x
 *       rows) the card is one line: the usage line.</li>
 * </ul>
 *
 * <p>Not thread-safe: TUI event-loop thread only.
 */
public final class HelpCard implements Overlay {

    /** Share of the pane (content rows) the full card may cover. */
    public static final double HEIGHT_FRACTION = 0.4;
    /** Narrower terminals get the collapsed card. */
    public static final int COLLAPSE_COLUMNS = 80;
    /** Shorter terminals get the collapsed card. */
    public static final int COLLAPSE_ROWS = 24;
    /** Content rows of a {@value #COLLAPSE_ROWS}-row terminal with a prompt. */
    static final int COLLAPSE_CONTENT_ROWS = COLLAPSE_ROWS - ViewManager.FIXED_ROWS - ViewManager.PROMPT_ROWS;
    /** Widest box (columns, borders included). */
    public static final int MAX_WIDTH = 100;

    private static final AttributedStyle HEAD = Text.BOX.bold();
    private static final AttributedStyle NAME = Text.BOX.foreground(208).bold();

    private final CommandHelp help;
    private int top;
    private int lastBodyRows = 1;
    private int lastTotal;
    private boolean collapsed;
    private CommandHelp.Argument active;
    private boolean revealActive;

    public HelpCard(CommandHelp help) {
        this.help = Objects.requireNonNull(help, "help");
    }

    /** The command shown. */
    public CommandHelp help() {
        return help;
    }

    /** The argument under the cursor (highlighted in the card), or null. */
    public CommandHelp.Argument active() {
        return active;
    }

    /** Sets the highlighted argument; when it changed and {@code reveal}, the next frame scrolls to it. */
    public void setActive(CommandHelp.Argument a, boolean reveal) {
        if (!Objects.equals(a, active)) {
            active = a;
            revealActive = a != null && reveal;
        }
    }

    /** First body line shown (scroll position). */
    public int firstLine() {
        return top;
    }

    /** True when the last frame drew the one-line card. */
    public boolean isCollapsed() {
        return collapsed;
    }

    /** True when the last frame could not show every line (PgUp/PgDn scroll). */
    public boolean isScrollable() {
        return !collapsed && lastTotal > lastBodyRows;
    }

    /** Scrolls one page down; false when already at the end (or nothing to scroll). */
    public boolean pageDown() {
        int max = Math.max(0, lastTotal - lastBodyRows);
        int t = Math.min(max, top + Math.max(1, lastBodyRows - 1));
        boolean moved = t != top;
        top = t;
        return moved;
    }

    /** Scrolls one page up; false when already at the start. */
    public boolean pageUp() {
        int t = Math.max(0, top - Math.max(1, lastBodyRows - 1));
        boolean moved = t != top;
        top = t;
        return moved;
    }

    /** True when a frame of this size shows the one-line card. */
    public static boolean collapses(int maxWidth, int maxHeight) {
        return maxWidth < COLLAPSE_COLUMNS || maxHeight < COLLAPSE_CONTENT_ROWS;
    }

    @Override
    public List<AttributedString> render(int maxWidth, int maxHeight) {
        if (maxWidth < 1 || maxHeight < 1) return List.of();
        collapsed = collapses(maxWidth, maxHeight) || maxHeight < 3;
        if (collapsed) {
            AttributedString line = new AttributedStringBuilder().style(Text.BOX).append(" ")
                .style(NAME).append(help.name())
                .style(Text.BOX).append(help.usageTail().substring(Math.min(help.usageTail().length(), help.name().length())))
                .toAttributedString();
            int w = Math.min(maxWidth, Math.max(line.columnLength() + 1, 1));
            return List.of(Text.pad(Text.ellipsize(line, w), w, Text.BOX));
        }
        int boxW = Math.min(maxWidth, MAX_WIDTH);
        int inner = Math.max(1, boxW - 4);
        int[] at = {-1, 0};
        List<AttributedString> all = lines(help, inner, active, at);
        int rows = Math.max(3, Math.min(maxHeight, (int) Math.ceil(maxHeight * HEIGHT_FRACTION)));
        int body = Math.min(all.size(), rows - 2);
        lastBodyRows = Math.max(1, body);
        lastTotal = all.size();
        if (revealActive && at[0] >= 0) {
            int len = Math.min(at[1], Math.max(1, body));
            if (at[0] < top) top = at[0];
            else if (at[0] + len > top + body) top = at[0] + len - body;
        }
        revealActive = false;
        top = Math.max(0, Math.min(top, all.size() - body));
        String title = help.name() + (help.group().isEmpty() ? "" : "  [" + help.group() + "]");
        if (all.size() > body) {
            title += "  " + (top + 1) + "-" + (top + body) + "/" + all.size()
                + (top + body < all.size() ? " PgDn" : " PgUp");
        }
        return Text.box(title, new ArrayList<>(all.subList(top, top + body)), inner);
    }

    /** The card sits at the left edge of the pane, above the prompt marker. */
    @Override
    public int anchorColumn() {
        return 0;
    }

    // ------------------------------------------------------------------ content

    /**
     * The card's body at {@code width} columns: usage, description, arguments, examples, then the
     * extended help. Also used by the Help view.
     */
    public static List<AttributedString> lines(CommandHelp h, int width) {
        return lines(h, width, null, null);
    }

    /**
     * Like {@link #lines(CommandHelp, int)}, with {@code active} highlighted (ticket 2004): its row
     * is drawn selected, and its description, default and allowed values are shown in full. When
     * {@code at} is given, it receives {@code {first line, line count}} of the active argument
     * ({@code -1} when none).
     */
    static List<AttributedString> lines(CommandHelp h, int width, CommandHelp.Argument active, int[] at) {
        if (at != null) {
            at[0] = -1;
            at[1] = 0;
        }
        int w = Math.max(8, width);
        List<AttributedString> out = new ArrayList<>();
        for (String l : wrap(h.usage(), w)) out.add(styled(l, h.name()));
        if (!h.description().isEmpty()) {
            for (String l : wrap(h.description(), w)) out.add(new AttributedString(l, Text.BOX));
        }
        if (!h.arguments().isEmpty()) {
            out.add(AttributedString.EMPTY);
            out.add(new AttributedString("Arguments", HEAD));
            int nameW = 0;
            for (CommandHelp.Argument a : h.arguments()) nameW = Math.max(nameW, Text.width(a.name()));
            nameW = Math.min(nameW, Math.max(4, w / 3));
            for (CommandHelp.Argument a : h.arguments()) {
                boolean act = a.equals(active);
                int first = out.size();
                String name = Text.ellipsize(a.name(), nameW);
                String head = "  " + name + " ".repeat(Math.max(0, nameW - Text.width(name)))
                    + "  " + a.type() + ", " + a.requirement();
                if (act) {
                    out.add(Text.pad(Text.ellipsize(new AttributedString(head, Text.SELECTED), w), w, Text.SELECTED));
                } else {
                    AttributedStringBuilder b = new AttributedStringBuilder().style(Text.BOX).append("  ")
                        .style(a.required() ? NAME : HEAD).append(name)
                        .style(Text.BOX).append(head.substring(2 + name.length()));
                    out.add(Text.ellipsize(b.toAttributedString(), w));
                }
                if (!a.description().isEmpty()) {
                    for (String l : wrap(a.description(), w - 6)) {
                        out.add(new AttributedString("      " + l, act ? Text.BOX : Text.BOX_DIM));
                    }
                }
                if (act) {
                    String vals = allowedValues(a);
                    if (!vals.isEmpty()) {
                        for (String l : wrap(vals, w - 6)) out.add(new AttributedString("      " + l, NAME));
                    }
                    if (at != null) {
                        at[0] = first;
                        at[1] = out.size() - first;
                    }
                }
            }
        }
        if (!h.examples().isEmpty()) {
            out.add(AttributedString.EMPTY);
            out.add(new AttributedString("Examples", HEAD));
            for (String ex : h.examples()) {
                for (String l : wrap(ex, w - 2)) out.add(new AttributedString("  " + l, Text.BOX));
            }
        }
        if (!h.details().isEmpty()) {
            out.add(AttributedString.EMPTY);
            out.add(new AttributedString("Details", HEAD));
            boolean first = true;
            for (String para : h.details().split("\\n\\s*\\n")) {
                if (para.isBlank()) continue;
                if (!first) out.add(AttributedString.EMPTY);
                first = false;
                for (String l : wrap(para, w)) out.add(new AttributedString(l, Text.BOX_DIM));
            }
        }
        return out;
    }

    /** What the active argument accepts: listed values, or the source names the popup lists. */
    private static String allowedValues(CommandHelp.Argument a) {
        if ("source".equals(a.bareName())) return "Values: source names (the popup lists them)";
        if (a.values().isEmpty()) return "";
        return "Values: " + String.join(" | ", a.values());
    }

    /** The usage line with the command name highlighted. */
    private static AttributedString styled(String line, String name) {
        int i = line.indexOf(name);
        if (i < 0) return new AttributedString(line, Text.BOX);
        return new AttributedStringBuilder().style(Text.BOX).append(line.substring(0, i))
            .style(NAME).append(name).style(Text.BOX).append(line.substring(i + name.length()))
            .toAttributedString();
    }

    /**
     * Word-wraps {@code s} to {@code width} columns: whitespace runs (line breaks included) become
     * one space, a word longer than the width is cut. Returns at least one line.
     */
    public static List<String> wrap(String s, int width) {
        int w = Math.max(1, width);
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        int lineW = 0;
        for (String word : (s == null ? "" : s).trim().split("\\s+")) {
            if (word.isEmpty()) continue;
            int ww = Text.width(word);
            while (ww > w) { // hard cut
                if (lineW > 0) {
                    out.add(line.toString());
                    line.setLength(0);
                    lineW = 0;
                }
                String head = new AttributedString(word).columnSubSequence(0, w).toString();
                out.add(head);
                word = word.substring(head.length());
                ww = Text.width(word);
            }
            if (word.isEmpty()) continue;
            if (lineW > 0 && lineW + 1 + ww > w) {
                out.add(line.toString());
                line.setLength(0);
                lineW = 0;
            }
            if (lineW > 0) {
                line.append(' ');
                lineW++;
            }
            line.append(word);
            lineW += ww;
        }
        if (lineW > 0 || out.isEmpty()) out.add(line.toString());
        return out;
    }
}
