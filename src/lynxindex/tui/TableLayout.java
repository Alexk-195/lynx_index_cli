// @file_purpose Column layout and row rendering for the list views of the TUI (Sources, MCP log): width allocation with drop priority and one flexible column, header row, rule, selection gutter, aligned ellipsized cells
// @keywords TableLayout Col widths priority flex right-aligned header rule selected row gutter ellipsize groupDigits thousands separator Sources view MCP log view
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;

/**
 * A small table layout for the list views (ticket 1966): one row per entry, a header row and a dim
 * rule, a two-column selection gutter ({@code ▸ }) and two spaces between columns.
 *
 * <p><b>Widths.</b> Every column has a minimum and a preferred width and a priority. When even the
 * minimums do not fit, the column with the lowest priority is dropped (repeatedly). The space left
 * then grows the columns towards their preferred width, highest priority first, and whatever
 * remains goes to the one flexible column (the free text, e.g. a description), which also grows
 * towards its own preferred width in priority order first.
 */
final class TableLayout {

    /** Left gutter: selection marker plus a space. */
    static final int GUTTER = 2;
    /** Spaces between two columns. */
    static final int GAP = 2;

    static final AttributedStyle HEADER = Text.CYAN.bold();

    /**
     * One column.
     *
     * @param title    header text
     * @param min      minimum width
     * @param pref     preferred width (the flexible column takes everything left over)
     * @param priority higher = kept longer when the table is narrow
     * @param right    right-aligned (numbers)
     * @param flex     takes the remaining width
     */
    record Col(String title, int min, int pref, int priority, boolean right, boolean flex) {
        static Col left(String title, int min, int pref, int priority) {
            return new Col(title, min, pref, priority, false, false);
        }

        static Col right(String title, int min, int pref, int priority) {
            return new Col(title, min, pref, priority, true, false);
        }

        /** The flexible column: grows to {@code pref} in priority order, then takes all that is left. */
        static Col flex(String title, int min, int pref, int priority) {
            return new Col(title, min, pref, priority, false, true);
        }
    }

    private final List<Col> cols;
    /** Width per column; 0 = dropped. */
    private final int[] widths;

    TableLayout(List<Col> cols, int width) {
        this.cols = List.copyOf(cols);
        this.widths = layout(this.cols, width);
    }

    /** Width of column {@code i} (0 when it was dropped). */
    int width(int i) {
        return widths[i];
    }

    /** True when column {@code i} is shown. */
    boolean shown(int i) {
        return widths[i] > 0;
    }

    static int[] layout(List<Col> cols, int width) {
        int n = cols.size();
        int[] w = new int[n];
        boolean[] on = new boolean[n];
        java.util.Arrays.fill(on, true);
        int avail = Math.max(1, width - GUTTER);
        while (true) {
            int need = 0;
            int count = 0;
            for (int i = 0; i < n; i++) {
                if (!on[i]) continue;
                need += cols.get(i).min();
                count++;
            }
            need += GAP * Math.max(0, count - 1);
            if (need <= avail || count <= 1) break;
            int drop = -1;
            for (int i = 0; i < n; i++) {
                if (on[i] && (drop < 0 || cols.get(i).priority() < cols.get(drop).priority())) drop = i;
            }
            on[drop] = false;
        }
        int used = 0;
        int count = 0;
        for (int i = 0; i < n; i++) {
            if (!on[i]) continue;
            w[i] = cols.get(i).min();
            used += w[i];
            count++;
        }
        used += GAP * Math.max(0, count - 1);
        int left = Math.max(0, avail - used);
        // grow towards the preferred widths, highest priority first
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) if (on[i]) order.add(i);
        order.sort((a, b) -> Integer.compare(cols.get(b).priority(), cols.get(a).priority()));
        for (int i : order) {
            int grow = Math.min(left, Math.max(0, cols.get(i).pref() - w[i]));
            w[i] += grow;
            left -= grow;
        }
        int flex = -1;
        for (int i = 0; i < n; i++) if (on[i] && cols.get(i).flex()) flex = i;
        if (flex >= 0) {
            w[flex] += left;
        } else if (count == 1) {
            for (int i = 0; i < n; i++) if (on[i]) w[i] = Math.max(w[i], Math.min(avail, w[i] + left));
        }
        if (count == 1) { // a lone column never exceeds the width
            for (int i = 0; i < n; i++) if (on[i]) w[i] = Math.min(w[i], avail);
        }
        return w;
    }

    /** The header row (column titles in {@link #HEADER} style). */
    AttributedString header(int width) {
        List<AttributedString> cells = new ArrayList<>();
        for (Col c : cols) cells.add(new AttributedString(c.title(), HEADER));
        return row(cells, false, width);
    }

    /** A dim rule under the header. */
    static AttributedString rule(int width) {
        return new AttributedString("━".repeat(Math.max(0, width)), Text.DIM);
    }

    /**
     * One row: the cells (one per column, styled), cut with an ellipsis and aligned. A selected row
     * gets the {@code ▸} marker and the {@link Text#SELECTED} style across the whole width.
     */
    AttributedString row(List<AttributedString> cells, boolean selected, int width) {
        AttributedStringBuilder b = new AttributedStringBuilder();
        b.style(selected ? Text.SELECTED.bold() : Text.ACCENT.bold()).append(selected ? "▸ " : "  ");
        boolean first = true;
        for (int i = 0; i < cols.size(); i++) {
            if (widths[i] <= 0) continue;
            if (!first) b.style(selected ? Text.SELECTED : AttributedStyle.DEFAULT).append(" ".repeat(GAP));
            first = false;
            AttributedString cell = i < cells.size() && cells.get(i) != null ? cells.get(i) : AttributedString.EMPTY;
            if (selected) cell = new AttributedString(cell.toString(), Text.SELECTED);
            cell = Text.ellipsize(cell, widths[i]);
            int pad = widths[i] - cell.columnLength();
            AttributedStyle padStyle = selected ? Text.SELECTED : AttributedStyle.DEFAULT;
            // the builder's current style would override the cell's own: DEFAULT before each cell
            if (cols.get(i).right()) {
                b.style(padStyle).append(" ".repeat(pad)).style(AttributedStyle.DEFAULT).append(cell);
            } else {
                b.style(AttributedStyle.DEFAULT).append(cell).style(padStyle).append(" ".repeat(pad));
            }
        }
        AttributedString s = b.toAttributedString();
        return selected ? Text.pad(s, width, Text.SELECTED) : Text.fit(s, width);
    }

    /** {@code 1204877} as {@code 1 204 877} (thin, locale-free grouping). */
    static String groupDigits(long n) {
        String s = Long.toString(Math.abs(n));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) sb.append(' ');
            sb.append(s.charAt(i));
        }
        return (n < 0 ? "-" : "") + sb;
    }

    /** {@code 45s ago}, {@code 12m ago}, {@code 3h ago}, {@code 2d ago} for an age in seconds. */
    static String ago(long seconds) {
        long s = Math.max(0, seconds);
        if (s < 60) return s + "s ago";
        if (s < 3600) return (s / 60) + "m ago";
        if (s < 86_400) return (s / 3600) + "h ago";
        return (s / 86_400) + "d ago";
    }

    /**
     * Index of the first visible row so that {@code selected} is inside a window of {@code rows}
     * rows, moving {@code top} as little as possible.
     */
    static int scrollTop(int top, int selected, int count, int rows) {
        if (rows <= 0 || count <= 0) return 0;
        int t = top;
        if (selected >= 0) {
            if (selected < t) t = selected;
            if (selected >= t + rows) t = selected - rows + 1;
        }
        return Math.max(0, Math.min(t, Math.max(0, count - rows)));
    }

    /** Word-wraps plain text to {@code width} columns (long words are cut), at most {@code max} lines. */
    static List<String> wrap(String text, int width, int max) {
        List<String> out = new ArrayList<>();
        int w = Math.max(1, width);
        for (String para : (text == null ? "" : text).split("\n", -1)) {
            String rest = para.replace('\t', ' ').replace('\r', ' ');
            if (rest.isEmpty()) {
                out.add("");
            }
            while (!rest.isEmpty()) {
                if (Text.width(rest) <= w) {
                    out.add(rest);
                    break;
                }
                String head = new AttributedString(rest).columnSubSequence(0, w).toString();
                int cut = head.lastIndexOf(' ');
                if (cut > w / 3) head = head.substring(0, cut);
                out.add(head);
                rest = rest.substring(head.length()).stripLeading();
            }
            if (out.size() >= max) break;
        }
        if (out.size() > max) return new ArrayList<>(out.subList(0, max));
        return out;
    }
}
