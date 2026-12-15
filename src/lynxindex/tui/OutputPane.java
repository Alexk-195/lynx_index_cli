// @file_purpose Scrollable output pane of the TUI Search view: bounded scrollback of command blocks (dynamic echo header + captured output re-flowed at the pane width), PgUp/PgDn and wheel scrolling, follow-bottom, "N more lines" marker, clear
// @keywords OutputPane scrollback follow-bottom pageUp pageDown wheel scrollOffset more lines below marker maxLines re-flow fromAnsi soft wrap Block header CapturedOutput render width clear
package lynxindex.tui;

import lynxindex.CapturedOutput;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * The output pane of the Search view (ticket 1965). It holds <b>blocks</b> in the order they were
 * added (for commands: submit order, whatever order the commands finish in). A block is an optional
 * header line computed at every frame (the command echo with its live state, e.g. {@code queued #2})
 * plus a {@link CapturedOutput}. The captured output is stored structurally, so tables are laid
 * out again at the current pane width when it changes; text lines wider than the pane are soft
 * wrapped. ANSI styling in the captured lines is kept.
 *
 * <p><b>Scrolling.</b> The pane follows the bottom while new output arrives. PgUp/PgDn and the
 * mouse wheel scroll; while scrolled up, the view stays where it is when more output arrives and the
 * last row says how many lines are below. {@link #scrollToBottom()} (done on every submit) follows
 * the bottom again.
 *
 * <p><b>Bounded.</b> At most {@code maxLines} rendered lines are kept: the oldest blocks are dropped
 * once they have scrolled out of that window (a block whose output is still growing is kept, but
 * only its last lines are shown).
 *
 * <p>Not thread-safe: used on the TUI event-loop thread. The captured outputs it reads are
 * thread-safe and may grow on worker threads.
 */
public final class OutputPane {

    /** Default bound of the scrollback, in rendered lines. */
    public static final int DEFAULT_MAX_LINES = 10_000;
    /** Lines one mouse wheel step scrolls. */
    public static final int WHEEL_LINES = 3;

    /** One block: a live header (or none) and its output. */
    private static final class Block {
        final Supplier<AttributedString> header;
        final CapturedOutput output;
        /** Returns true once the output can no longer grow (droppable when scrolled out). */
        final java.util.function.BooleanSupplier finished;
        int cachedWidth = -1;
        int cachedSize = -1;
        List<AttributedString> cached = List.of();

        Block(Supplier<AttributedString> header, CapturedOutput output, java.util.function.BooleanSupplier finished) {
            this.header = header;
            this.output = output;
            this.finished = finished;
        }

        List<AttributedString> body(int width) {
            int size = output == null ? 0 : output.size();
            if (width != cachedWidth || size != cachedSize) {
                List<AttributedString> out = new ArrayList<>();
                if (output != null) for (String s : output.render(width)) wrap(s, width, out);
                cached = out;
                cachedWidth = width;
                cachedSize = size;
            }
            return cached;
        }
    }

    private final int maxLines;
    private final List<Block> blocks = new ArrayList<>();
    /** Lines scrolled up from the bottom; 0 = follow the bottom. */
    private int offset;
    private int lastTotal = -1;
    private int lastWidth = -1;
    private int lastHeight = 20;

    public OutputPane() {
        this(DEFAULT_MAX_LINES);
    }

    public OutputPane(int maxLines) {
        this.maxLines = Math.max(10, maxLines);
    }

    // ------------------------------------------------------------------ content

    /**
     * Adds a block at the end.
     *
     * @param header   the header line, computed per frame; {@code null} = no header
     * @param output   the block's output (may still grow)
     * @param finished true once the output is complete
     */
    public void add(Supplier<AttributedString> header, CapturedOutput output, java.util.function.BooleanSupplier finished) {
        blocks.add(new Block(header, output, finished == null ? () -> true : finished));
    }

    /** Adds finished text lines (ANSI styling allowed), e.g. a message of the view itself. */
    public void addLines(List<String> lines) {
        CapturedOutput o = new CapturedOutput();
        for (String l : lines) o.stream().println(l);
        o.flushPartial();
        add(null, o, () -> true);
    }

    /** Adds one finished text line. */
    public void addLine(String line) {
        addLines(List.of(line));
    }

    /** Removes everything (the {@code clear} command). */
    public void clear() {
        blocks.clear();
        offset = 0;
        lastTotal = -1;
    }

    /** Number of blocks kept. */
    public int blockCount() {
        return blocks.size();
    }

    // ------------------------------------------------------------------ scrolling

    /** Lines scrolled up from the bottom (0 = following the bottom). */
    public int scrollOffset() {
        return offset;
    }

    public boolean isFollowing() {
        return offset == 0;
    }

    /** Scrolls one page up (pane height minus one line). */
    public void pageUp() {
        scrollBy(Math.max(1, lastHeight - 1));
    }

    /** Scrolls one page down; at the end the pane follows the bottom again. */
    public void pageDown() {
        scrollBy(-Math.max(1, lastHeight - 1));
    }

    /** Scrolls {@code lines} up (positive) or down (negative). */
    public void scrollBy(int lines) {
        offset = Math.max(0, offset + lines);
        if (lastTotal >= 0) offset = Math.min(offset, Math.max(0, lastTotal - lastHeight));
    }

    /** Follows the bottom again. */
    public void scrollToBottom() {
        offset = 0;
    }

    // ------------------------------------------------------------------ rendering

    /** All lines at {@code width}, oldest first, bounded to {@code maxLines} (prunes old blocks). */
    public List<AttributedString> lines(int width) {
        int w = Math.max(1, width);
        List<List<AttributedString>> parts = new ArrayList<>(blocks.size());
        int total = 0;
        for (Block b : blocks) {
            List<AttributedString> part = new ArrayList<>();
            if (b.header != null) {
                AttributedString h = b.header.get();
                if (h != null) wrap(h, w, part);
            }
            part.addAll(b.body(w));
            parts.add(part);
            total += part.size();
        }
        // Drop whole finished blocks from the top while the rest still fills the bound.
        while (blocks.size() > 1 && total - parts.get(0).size() >= maxLines && blocks.get(0).finished.getAsBoolean()) {
            total -= parts.get(0).size();
            parts.remove(0);
            blocks.remove(0);
        }
        List<AttributedString> all = new ArrayList<>(Math.min(total, maxLines));
        int skip = Math.max(0, total - maxLines);
        for (List<AttributedString> part : parts) {
            if (skip >= part.size()) {
                skip -= part.size();
                continue;
            }
            all.addAll(skip == 0 ? part : part.subList(skip, part.size()));
            skip = 0;
        }
        return all;
    }

    /**
     * The visible rows: at most {@code height} lines. While scrolled up, the last row is the
     * {@code N more lines below} marker.
     */
    public List<AttributedString> render(int width, int height) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        List<AttributedString> all = lines(w);
        int total = all.size();
        if (offset > 0 && lastTotal >= 0 && w == lastWidth && total > lastTotal) {
            offset += total - lastTotal; // keep the view still while output arrives below
        }
        offset = Math.max(0, Math.min(offset, Math.max(0, total - h)));
        lastTotal = total;
        lastWidth = w;
        lastHeight = h;

        List<AttributedString> out = new ArrayList<>(h);
        if (offset == 0) {
            for (int i = Math.max(0, total - h); i < total; i++) out.add(all.get(i));
            return out;
        }
        int rows = Math.max(1, h - 1);
        int end = total - offset;
        int start = Math.max(0, end - rows);
        for (int i = start; i < end; i++) out.add(all.get(i));
        while (out.size() < rows) out.add(AttributedString.EMPTY);
        if (h > 1) out.add(moreMarker(offset, w));
        return out;
    }

    /** The marker row shown while scrolled up. */
    static AttributedString moreMarker(int below, int w) {
        String t = " ↓ " + below + (below == 1 ? " more line" : " more lines") + " below (PgDn) ";
        AttributedStringBuilder b = new AttributedStringBuilder().style(Text.DIM).append("━━")
            .style(Text.WARN).append(t)
            .style(Text.DIM).append("━".repeat(Math.max(0, w - 2 - Text.width(t))));
        return Text.fit(b.toAttributedString(), w);
    }

    // ------------------------------------------------------------------ helpers

    /** Converts one captured line (ANSI allowed) and soft wraps it at {@code w} columns into {@code out}. */
    static void wrap(String ansiLine, int w, List<AttributedString> out) {
        wrap(AttributedString.fromAnsi(ansiLine == null ? "" : ansiLine.replace("\t", "    ")), w, out);
    }

    static void wrap(AttributedString s, int w, List<AttributedString> out) {
        int len = s.columnLength();
        if (len <= w) {
            out.add(s);
            return;
        }
        for (int from = 0; from < len; ) {
            int to = Math.min(len, from + w);
            AttributedString part = s.columnSubSequence(from, to);
            if (part.columnLength() == 0) { // a wide character that does not fit: avoid looping
                to = Math.min(len, from + 2);
                part = s.columnSubSequence(from, to);
            }
            out.add(part);
            from = to;
        }
    }

    /** The lines as plain text without styling (tests). */
    public List<String> plainLines(int width) {
        List<String> out = new ArrayList<>();
        for (AttributedString a : lines(width)) out.add(a.toString());
        return out;
    }
}
