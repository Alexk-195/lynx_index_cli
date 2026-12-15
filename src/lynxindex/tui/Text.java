// @file_purpose Styles and column-aware AttributedString helpers of the terminal UI: fit, pad with the last character's style, ellipsis, overlay compositing, bordered boxes
// @keywords Text fit padLastStyle ellipsize overlayAt box border AttributedStyle TAB_ON TAB_OFF BAR HINT_KEY HINT_LABEL columnSubSequence styleAt
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;

/** Shared styles and width helpers (ticket 1964). All widths are terminal columns. */
public final class Text {

    public static final AttributedStyle DEFAULT = AttributedStyle.DEFAULT;
    public static final AttributedStyle DIM = AttributedStyle.DEFAULT.foreground(AttributedStyle.BRIGHT + AttributedStyle.BLACK);
    public static final AttributedStyle ACCENT = AttributedStyle.DEFAULT.foreground(208);
    public static final AttributedStyle CYAN = AttributedStyle.DEFAULT.foreground(AttributedStyle.CYAN);
    public static final AttributedStyle OK = AttributedStyle.DEFAULT.foreground(AttributedStyle.GREEN);
    public static final AttributedStyle WARN = AttributedStyle.DEFAULT.foreground(AttributedStyle.YELLOW);
    public static final AttributedStyle BAD = AttributedStyle.DEFAULT.foreground(AttributedStyle.RED);
    /** Bars (tab bar, status bar). */
    public static final AttributedStyle BAR = AttributedStyle.DEFAULT.background(236).foreground(250);
    public static final AttributedStyle TAB_ON = AttributedStyle.DEFAULT.background(208).foreground(16).bold();
    public static final AttributedStyle TAB_OFF = BAR;
    /** Key hint in the tab bar (F10 Exit): key name and label (mc/htop style). */
    public static final AttributedStyle HINT_KEY = AttributedStyle.DEFAULT.background(236).foreground(255).bold();
    public static final AttributedStyle HINT_LABEL = AttributedStyle.DEFAULT.background(AttributedStyle.CYAN).foreground(AttributedStyle.BLACK);
    /** Dialog boxes and overlays. */
    public static final AttributedStyle BOX = AttributedStyle.DEFAULT.background(238).foreground(252);
    public static final AttributedStyle BOX_BORDER = AttributedStyle.DEFAULT.background(238).foreground(208);
    /** Secondary text inside a box (completion descriptions). */
    public static final AttributedStyle BOX_DIM = AttributedStyle.DEFAULT.background(238).foreground(245);
    /** The selected row of a list overlay (completion popup). */
    public static final AttributedStyle SELECTED = AttributedStyle.DEFAULT.background(208).foreground(16);

    private Text() {}

    /** Collapses whitespace runs to single spaces and trims; null gives an empty string. */
    public static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").trim();
    }

    /** Cuts {@code s} to at most {@code w} columns. */
    public static AttributedString fit(AttributedString s, int w) {
        if (w <= 0) return AttributedString.EMPTY;
        return s.columnLength() > w ? s.columnSubSequence(0, w) : s;
    }

    /** Cuts to {@code w} columns, ending in an ellipsis when something was cut. */
    public static AttributedString ellipsize(AttributedString s, int w) {
        if (w <= 0) return AttributedString.EMPTY;
        if (s.columnLength() <= w) return s;
        if (w == 1) return new AttributedString("…", styleAtEnd(s.columnSubSequence(0, 1)));
        AttributedString head = s.columnSubSequence(0, w - 1);
        return new AttributedStringBuilder().append(head).style(styleAtEnd(head)).append("…").toAttributedString();
    }

    /** Plain-string variant of {@link #ellipsize(AttributedString, int)}. */
    public static String ellipsize(String s, int w) {
        return ellipsize(new AttributedString(s), w).toString();
    }

    /** The style of the last character ({@link AttributedStyle#DEFAULT} for an empty string). */
    public static AttributedStyle styleAtEnd(AttributedString s) {
        return s.length() == 0 ? AttributedStyle.DEFAULT : s.styleAt(s.length() - 1);
    }

    /** Fits to exactly {@code w} columns, padding with spaces in {@code padStyle}. */
    public static AttributedString pad(AttributedString s, int w, AttributedStyle padStyle) {
        AttributedString f = fit(s, w);
        int missing = w - f.columnLength();
        if (missing <= 0) return f;
        return new AttributedStringBuilder().append(f).style(padStyle).append(" ".repeat(missing)).toAttributedString();
    }

    /**
     * Fits to exactly {@code w} columns, padding with the last character's style, so a bar's
     * background runs to the right edge (mock lesson: padding in the default style leaves a gap).
     */
    public static AttributedString padLastStyle(AttributedString s, int w) {
        return pad(s, w, styleAtEnd(s));
    }

    /** Column width of a plain string. */
    public static int width(String s) {
        return new AttributedString(s).columnLength();
    }

    /**
     * Draws {@code top} over {@code base} starting at column {@code col}; the result is
     * {@code w} columns wide (base padded with default spaces where shorter).
     */
    public static AttributedString overlayAt(AttributedString base, AttributedString top, int col, int w) {
        int c = Math.max(0, Math.min(col, w));
        AttributedString b = pad(base, w, AttributedStyle.DEFAULT);
        AttributedString t = fit(top, w - c);
        int end = c + t.columnLength();
        AttributedStringBuilder sb = new AttributedStringBuilder();
        sb.append(b.columnSubSequence(0, c));
        sb.append(t);
        if (end < w) sb.append(b.columnSubSequence(end, w));
        return fit(sb.toAttributedString(), w);
    }

    /**
     * A bordered box: title in the top border, {@code body} lines inside. The box is
     * {@code innerWidth + 4} columns wide (border plus one space on each side).
     */
    public static List<AttributedString> box(String title, List<AttributedString> body, int innerWidth) {
        int iw = Math.max(1, innerWidth);
        List<AttributedString> out = new ArrayList<>();
        String t = title == null || title.isEmpty() ? "" : " " + ellipsize(title, Math.max(0, iw - 2)) + " ";
        AttributedStringBuilder top = new AttributedStringBuilder().style(BOX_BORDER).append("┏━")
            .style(BOX_BORDER.bold()).append(t)
            .style(BOX_BORDER).append("━".repeat(Math.max(0, iw + 1 - width(t)))).append("┓");
        out.add(top.toAttributedString());
        for (AttributedString line : body) {
            // DEFAULT before appending: the builder's current style would override the line's own styles
            out.add(new AttributedStringBuilder().style(BOX_BORDER).append("┃ ")
                .style(AttributedStyle.DEFAULT).append(pad(line, iw, BOX))
                .style(BOX_BORDER).append(" ┃").toAttributedString());
        }
        out.add(new AttributedString("┗" + "━".repeat(iw + 2) + "┛", BOX_BORDER));
        return out;
    }
}
