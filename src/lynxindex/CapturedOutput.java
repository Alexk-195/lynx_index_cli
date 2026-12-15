// @file_purpose In-memory line sink for captured command output: ANSI-styled text lines plus structured tables that re-flow at a new width.
// @keywords CapturedOutput LineListener TableBlock flushPartial addTable splitLines re-flow
package lynxindex;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Collects the output of commands run through a {@link CapturedConsole} (ticket 1962) so a
 * TUI pane can show it instead of {@code System.out}.
 *
 * <p>Bytes written to {@link #stream()} are split into lines on {@code \n} (a trailing
 * {@code \r} is dropped); ANSI styling is kept as written. An unterminated line stays pending
 * until a newline arrives or {@link #flushPartial()} is called. Tables are stored as
 * {@link TableBlock}s with their structured data, so {@link #render(int)} can lay them out
 * again at a new pane width; plain text lines are returned unchanged.
 *
 * <p>An optional {@link LineListener} sees every completed line as it is captured (tables at
 * the width they were printed at), and an optional {@link ConsoleOutput.StatusListener}
 * receives spinner/progress status. All methods are thread-safe.
 */
public final class CapturedOutput {

    /** Receives each completed output line as it is captured. */
    @FunctionalInterface
    public interface LineListener {
        void onLine(String line);
    }

    /** One captured entry: either a text line or a table. */
    private interface Entry {
        void renderInto(List<String> out, int width);
    }

    private record TextEntry(String line) implements Entry {
        @Override public void renderInto(List<String> out, int width) { out.add(line); }
    }

    private static final class TableEntry implements Entry {
        final TableBlock block;
        final int capturedWidth;
        final List<String> capturedLines;

        TableEntry(TableBlock block, int capturedWidth) {
            this.block = block;
            this.capturedWidth = capturedWidth;
            this.capturedLines = block.render(capturedWidth);
        }

        @Override public void renderInto(List<String> out, int width) {
            out.addAll(width == capturedWidth ? capturedLines : block.render(width));
        }
    }

    /**
     * Structured table data plus the console settings it was printed with, so it can be
     * rendered again at any width with the same look.
     */
    public static final class TableBlock {
        private final List<ConsoleOutput.TableColumn> columns;
        private final List<ConsoleOutput.TableRow> rows;
        private final String summary;
        private final ConsoleOutput.OutputMode mode;
        private final boolean colors;
        private final int plainMaxWidth;

        public TableBlock(List<ConsoleOutput.TableColumn> columns, List<ConsoleOutput.TableRow> rows,
                          String summary, ConsoleOutput.OutputMode mode, boolean colors, int plainMaxWidth) {
            this.columns = List.copyOf(columns);
            List<ConsoleOutput.TableRow> copy = new ArrayList<>(rows.size());
            for (ConsoleOutput.TableRow r : rows) copy.add(new ConsoleOutput.TableRow(new ArrayList<>(r.getValues())));
            this.rows = Collections.unmodifiableList(copy);
            this.summary = summary;
            this.mode = mode;
            this.colors = colors;
            this.plainMaxWidth = plainMaxWidth;
        }

        public List<ConsoleOutput.TableColumn> getColumns() { return columns; }
        public List<ConsoleOutput.TableRow> getRows() { return rows; }
        public String getSummary() { return summary; }

        /** Renders the table as lines at {@code width} columns ({@code <= 0} = unlimited). */
        public List<String> render(int width) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            ConsoleOutput tmp = new ConsoleOutput(new PrintStream(buf, true, StandardCharsets.UTF_8), colors);
            tmp.setOutputMode(mode);
            tmp.setPlainMaxWidth(plainMaxWidth);
            if (width > 0) tmp.setOutputWidthProvider(() -> width);
            new ConsoleTables(tmp).print(columns, rows, summary);
            return splitLines(buf.toString(StandardCharsets.UTF_8));
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private final PrintStream stream;
    private volatile LineListener lineListener;
    private volatile ConsoleOutput.StatusListener statusListener;

    public CapturedOutput() {
        OutputStream sinkStream = new OutputStream() {
            @Override public void write(int b) { writeBytes(new byte[] {(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) { writeBytes(b, off, len); }
        };
        this.stream = new PrintStream(sinkStream, true, StandardCharsets.UTF_8);
    }

    /** The stream a {@link ConsoleOutput} writes to; its bytes become captured lines. */
    public PrintStream stream() {
        return stream;
    }

    public void setLineListener(LineListener listener) { this.lineListener = listener; }

    public void setStatusListener(ConsoleOutput.StatusListener listener) { this.statusListener = listener; }

    public ConsoleOutput.StatusListener getStatusListener() { return statusListener; }

    private volatile String lastStatus;

    /**
     * Records a spinner/progress status of the command writing here ({@code null} = cleared) and
     * forwards it to the {@linkplain #setStatusListener status listener}, if any (ticket 1967: the
     * TUI Tasks view reads it back with {@link #status()}).
     */
    public void reportStatus(String message) {
        lastStatus = message;
        ConsoleOutput.StatusListener l = statusListener;
        if (l != null) l.onStatus(message);
    }

    /** The last status reported with {@link #reportStatus}, or {@code null} when none or cleared. */
    public String status() { return lastStatus; }

    private synchronized void writeBytes(byte[] b, int off, int len) {
        int start = off;
        int end = off + len;
        for (int i = off; i < end; i++) {
            if (b[i] == '\n') {
                pending.write(b, start, i - start);
                commitPending();
                start = i + 1;
            }
        }
        if (start < end) pending.write(b, start, end - start);
    }

    /** Turns the pending bytes into a text line (dropping a trailing CR) and notifies the listener. */
    private void commitPending() {
        String line = pending.toString(StandardCharsets.UTF_8);
        pending.reset();
        if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
        addLine(line);
    }

    private void addLine(String line) {
        entries.add(new TextEntry(line));
        LineListener l = lineListener;
        if (l != null) l.onLine(line);
    }

    /**
     * Appends a structured table, rendered now at {@code width} for the listener and
     * re-renderable later via {@link #render(int)}. A pending unterminated text line is
     * committed first so the table starts on its own line.
     */
    public void addTable(TableBlock block, int width) {
        stream.flush(); // outside the sink lock: PrintStream locks itself, then calls writeBytes
        TableEntry e = new TableEntry(block, width);
        synchronized (this) {
            if (pending.size() > 0) commitPending();
            entries.add(e);
            LineListener l = lineListener;
            if (l != null) for (String line : e.capturedLines) l.onLine(line);
        }
    }

    /** Commits a pending unterminated line, if any (called when a command finishes). */
    public void flushPartial() {
        stream.flush();
        synchronized (this) {
            if (pending.size() > 0) commitPending();
        }
    }

    /** The captured lines as printed (tables at the width they were captured at). */
    /** The newest non-blank captured line (a table counts as its last line), or {@code null}. */
    public synchronized String lastLine() {
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            List<String> l = e instanceof TableEntry t ? t.capturedLines : List.of(((TextEntry) e).line());
            for (int j = l.size() - 1; j >= 0; j--) if (!l.get(j).isBlank()) return l.get(j);
        }
        return null;
    }

    public synchronized List<String> lines() {
        List<String> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e instanceof TableEntry t) out.addAll(t.capturedLines);
            else e.renderInto(out, 0);
        }
        return out;
    }

    /** The captured lines with every table re-flowed to {@code width} ({@code <= 0} = unlimited). */
    public synchronized List<String> render(int width) {
        List<String> out = new ArrayList<>();
        for (Entry e : entries) e.renderInto(out, width);
        return out;
    }

    /** All captured lines joined with {@code \n}, each terminated, as they would appear on a terminal. */
    public synchronized String text() {
        StringBuilder sb = new StringBuilder();
        for (String line : lines()) sb.append(line).append('\n');
        return sb.toString();
    }

    /** The structured tables captured so far, in order. */
    public synchronized List<TableBlock> tables() {
        List<TableBlock> out = new ArrayList<>();
        for (Entry e : entries) if (e instanceof TableEntry t) out.add(t.block);
        return out;
    }

    /** Number of captured entries (a table counts as one). */
    public synchronized int size() {
        return entries.size();
    }

    /** Drops all captured entries and any pending partial line. */
    public synchronized void clear() {
        entries.clear();
        pending.reset();
    }

    /** Splits rendered text into lines; a trailing newline does not produce an empty last line. */
    static List<String> splitLines(String text) {
        List<String> out = new ArrayList<>();
        if (text.isEmpty()) return out;
        String[] parts = text.split("\n", -1);
        int n = text.endsWith("\n") ? parts.length - 1 : parts.length;
        for (int i = 0; i < n; i++) {
            String p = parts[i];
            if (p.endsWith("\r")) p = p.substring(0, p.length() - 1);
            out.add(p);
        }
        return out;
    }
}
