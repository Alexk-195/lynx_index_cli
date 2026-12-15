// @file_purpose Centralized terminal output and formatting handler.
// @keywords Spinner ANSI printSuccess printError printTable TableColumn TableRow OutputMode setOutputWidthProvider getOutputWidth StatusListener printStatus
package lynxindex;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * Centralized terminal output and formatting handler.
 * Provides colored output, special characters, spinners, and formatting utilities.
 * The destination stream is injected at construction time; the CLI passes {@code System.out}
 * while the MCP server passes a per-call {@code PrintStream} wrapping a {@code ByteArrayOutputStream}.
 *
 * <p>Two optional hooks let a host (the TUI, ticket 1962) capture output without a terminal:
 * a {@linkplain #setOutputWidthProvider width provider} that tables and banners fit into, and a
 * {@linkplain #setStatusListener status listener} that receives spinner/progress status instead
 * of control sequences on the stream. Without them, behaviour is unchanged. See
 * {@link CapturedConsole} and {@link CapturedOutput}.
 */
public class ConsoleOutput {
    // ANSI Color Codes
    private static final String RESET = "\u001B[0m";
    private static final String RED = "\u001B[31m";
    private static final String GREEN = "\u001B[32m";
    private static final String YELLOW = "\u001B[33m";
    private static final String BLUE = "\u001B[34m";
    private static final String CYAN = "\u001B[36m";
    private static final String WHITE = "\u001B[37m";
    private static final String BOLD = "\u001B[1m";

    // Special Characters
    private static final String CHECK = "✓";
    private static final String CROSS = "✗";
    private static final String INFO = "ℹ";
    private static final String WARNING = "⚠";

    // Box Drawing Characters
    private static final String BOX_TOP_LEFT = "╔";
    private static final String BOX_TOP_RIGHT = "╗";
    private static final String BOX_BOTTOM_LEFT = "╚";
    private static final String BOX_BOTTOM_RIGHT = "╝";
    private static final String BOX_HORIZONTAL = "═";
    private static final String BOX_VERTICAL = "║";

    // Spinner Characters
    private static final String[] SPINNER_FRAMES = {"⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"};

    public enum OutputMode { DEFAULT, PLAIN }

    /**
     * Receives transient status text (spinner messages, progress heartbeats) instead of it
     * being written to a stream. {@code null} clears the status.
     */
    @FunctionalInterface
    public interface StatusListener {
        void onStatus(String message);
    }

    private final PrintStream out;
    private boolean colorsEnabled;
    private OutputMode outputMode = OutputMode.DEFAULT;
    private int plainMaxWidth = 500;
    private IntSupplier widthProvider;
    private StatusListener statusListener;

    /**
     * Creates a new ConsoleOutput instance writing to the given stream.
     * @param out           Destination stream (e.g. {@code System.out} for CLI, or a
     *                      {@code PrintStream} wrapping a {@code ByteArrayOutputStream} for MCP).
     * @param colorsEnabled Whether to enable ANSI color codes
     */
    public ConsoleOutput(PrintStream out, boolean colorsEnabled) {
        this.out = out;
        this.colorsEnabled = colorsEnabled;
    }

    /**
     * Creates a new ConsoleOutput instance writing to {@code System.out}.
     * @param colorsEnabled Whether to enable colored output
     */
    public ConsoleOutput(boolean colorsEnabled) {
        this(System.out, colorsEnabled);
    }

    /**
     * Creates a new ConsoleOutput instance with colors enabled, writing to {@code System.out}.
     */
    public ConsoleOutput() {
        this(System.out, true);
    }

    /**
     * Returns the underlying output stream.
     */
    public PrintStream getOut() {
        return out;
    }

    // ==================== Formatted Print Methods ====================

    /**
     * Prints a success message with a green checkmark.
     */
    public void printSuccess(String message) {
        if (outputMode == OutputMode.PLAIN) { out.println(message); return; }
        out.println(green(CHECK + " " + message));
    }

    /**
     * Prints an error message with a red cross.
     */
    public void printError(String message) {
        if (outputMode == OutputMode.PLAIN) { out.println("Error: " + message); return; }
        out.println(red(CROSS + " " + message));
    }

    /**
     * Prints an informational message with a cyan info icon.
     */
    public void printInfo(String message) {
        if (outputMode == OutputMode.PLAIN) { out.println(message); return; }
        out.println(cyan(INFO + " " + message));
    }

    /**
     * Prints a warning message with a yellow warning icon.
     */
    public void printWarning(String message) {
        // Plain mode (what MCP returns) has no icon, so label it like printError does ("Warning: ..."); callers pass no prefix.
        if (outputMode == OutputMode.PLAIN) {
            out.println(message.startsWith("Warning:") ? message : "Warning: " + message);
            return;
        }
        out.println(yellow(WARNING + " " + message));
    }

    /**
     * Prints source code in bold white.
     */
    public void printSourceCode(String message) {
        out.println(boldWhite(message));
    }

    /**
     * Prints text in cyan.
     */
    public void printCyan(String message) {
        out.println(cyan(message));
    }

    /**
     * Prints text in yellow with a warning icon.
     */
    public void printYellow(String message) {
        if (outputMode == OutputMode.PLAIN) { out.println(message); return; }
        out.println(yellow(WARNING + " " + message));
    }

    // ==================== Color Formatting Methods ====================

    /**
     * Formats text in red.
     */
    public String red(String text) {
        return colorize(text, RED);
    }

    /**
     * Formats text in green.
     */
    public String green(String text) {
        return colorize(text, GREEN);
    }

    /**
     * Formats text in yellow.
     */
    public String yellow(String text) {
        return colorize(text, YELLOW);
    }

    /**
     * Formats text in blue.
     */
    public String blue(String text) {
        return colorize(text, BLUE);
    }

    /**
     * Formats text in cyan.
     */
    public String cyan(String text) {
        return colorize(text, CYAN);
    }

    /**
     * Formats text in white.
     */
    public String white(String text) {
        return colorize(text, WHITE);
    }

    /**
     * Formats text in bold.
     */
    public String bold(String text) {
        return colorize(text, BOLD);
    }

    /**
     * Formats text in bold white.
     */
    public String boldWhite(String text) {
        if (!colorsEnabled) {
            return text;
        }
        return BOLD + WHITE + text + RESET;
    }

    /**
     * Formats text in bold blue.
     */
    public String boldBlue(String text) {
        if (!colorsEnabled) {
            return text;
        }
        return BOLD + BLUE + text + RESET;
    }

    /**
     * Applies a color to text with automatic reset.
     */
    public String colorize(String text, String colorCode) {
        if (!colorsEnabled || outputMode == OutputMode.PLAIN) {
            return text;
        }
        return colorCode + text + RESET;
    }

    /**
     * Returns the RESET code.
     */
    public String reset() {
        return colorsEnabled ? RESET : "";
    }

    // ==================== Box Drawing ====================

    /**
     * Prints a banner with a title surrounded by a box.
     */
    public void printBanner(String title) {
        int maxWidth = getOutputWidth();
        if (maxWidth >= 5 && title.length() + 4 > maxWidth) {
            title = title.substring(0, maxWidth - 4);
        }
        int width = title.length() + 4;
        String horizontalLine = BOX_HORIZONTAL.repeat(width - 2);

        out.println(cyan(BOX_TOP_LEFT + horizontalLine + BOX_TOP_RIGHT));
        out.println(cyan(BOX_VERTICAL + " " + title + " " + BOX_VERTICAL));
        out.println(cyan(BOX_BOTTOM_LEFT + horizontalLine + BOX_BOTTOM_RIGHT));
    }

    /**
     * Creates a horizontal line of a specified character.
     */
    public String horizontalLine(char character, int length) {
        return String.valueOf(character).repeat(length);
    }

    /**
     * Creates a horizontal line spanning the current {@linkplain #getOutputWidth() output width},
     * or 80 characters when no width provider is set.
     */
    public String horizontalLine(char character) {
        int w = getOutputWidth();
        return horizontalLine(character, w > 0 ? w : 80);
    }

    // ==================== Spinner Support ====================

    /**
     * Creates and returns a new Spinner instance.
     */
    public Spinner createSpinner(String message) {
        return new Spinner(message);
    }

    /**
     * A simple console spinner for showing progress.
     * Implements AutoCloseable to automatically stop when used with try-with-resources.
     */
    public class Spinner implements AutoCloseable {
        private final String message;
        private volatile boolean running;
        private Thread spinnerThread;
        private int frameIndex = 0;

        Spinner(String message) {
            this.message = message;
            this.running = false;
        }

        /**
         * Starts the spinner animation.
         */
        public void start() {
            if (running) {
                return;
            }

            running = true;
            if (statusListener != null) {
                // Captured output: report the status, never write control sequences.
                statusListener.onStatus(message);
                return;
            }
            spinnerThread = new Thread(() -> {
                try {
                    while (running) {
                        if (colorsEnabled) {
                            out.print("\r" + cyan(SPINNER_FRAMES[frameIndex] + " " + message));
                        } else {
                            out.print("\r" + message + "...");
                        }
                        out.flush();
                        frameIndex = (frameIndex + 1) % SPINNER_FRAMES.length;
                        Thread.sleep(80);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            spinnerThread.setDaemon(true);
            spinnerThread.start();
        }

        /**
         * Stops the spinner and clears the line.
         */
        public void stop() {
            if (!running) {
                return;
            }

            running = false;
            if (statusListener != null) {
                statusListener.onStatus(null);
                return;
            }
            if (spinnerThread != null) {
                try {
                    spinnerThread.join(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            out.print("\r" + " ".repeat(message.length() + 10) + "\r");
            out.flush();
        }

        /**
         * Stops the spinner and prints a success message.
         */
        public void succeed(String finalMessage) {
            stop();
            printSuccess(finalMessage);
        }

        /**
         * Stops the spinner and prints an error message.
         */
        public void fail(String finalMessage) {
            stop();
            printError(finalMessage);
        }

        /**
         * Automatically stops the spinner when closed (e.g., via try-with-resources).
         * This method is called automatically when the Spinner object is destroyed
         * through the AutoCloseable interface.
         */
        @Override
        public void close() {
            stop();
        }
    }

    // ==================== Utility Methods ====================

    /**
     * Sets whether colors should be enabled.
     */
    public void setColorsEnabled(boolean enabled) {
        this.colorsEnabled = enabled;
    }

    /**
     * Returns whether colors are currently enabled.
     */
    public boolean areColorsEnabled() {
        return colorsEnabled;
    }

    /**
     * Sets the output mode for this session.
     */
    public void setOutputMode(OutputMode mode) {
        this.outputMode = mode;
    }

    /**
     * Returns the current output mode.
     */
    public OutputMode getOutputMode() {
        return outputMode;
    }

    public void setPlainMaxWidth(int width) {
        this.plainMaxWidth = width;
    }

    public int getPlainMaxWidth() {
        return plainMaxWidth;
    }

    /**
     * Sets the supplier of the current output width in columns (e.g. the TUI pane width).
     * Decorated tables and banners are fitted into it; {@code null} (the default) or a
     * value {@code <= 0} means unlimited, i.e. the classic terminal behaviour.
     */
    public void setOutputWidthProvider(IntSupplier provider) {
        this.widthProvider = provider;
    }

    /** Returns the width provider, or {@code null} when output width is unlimited. */
    public IntSupplier getOutputWidthProvider() {
        return widthProvider;
    }

    /** Returns the current output width in columns, or 0 when unlimited. */
    public int getOutputWidth() {
        if (widthProvider == null) return 0;
        return Math.max(0, widthProvider.getAsInt());
    }

    /**
     * Sets the listener that receives spinner and progress status. When set, spinners do not
     * animate on the stream and {@link #printStatus} goes to the listener; {@code null} restores
     * the default (spinner frames on the stream, status lines on {@code System.err}).
     */
    public void setStatusListener(StatusListener listener) {
        this.statusListener = listener;
    }

    /** Returns the status listener, or {@code null} if none is set. */
    public StatusListener getStatusListener() {
        return statusListener;
    }

    /**
     * Reports transient progress (e.g. grep's "N files scanned" heartbeat). Goes to the
     * {@linkplain #setStatusListener status listener} when one is set, otherwise to
     * {@code System.err} so it never mixes with the command's stdout result.
     */
    public void printStatus(String message) {
        if (statusListener != null) {
            statusListener.onStatus(message);
        } else {
            System.err.println(message);
        }
    }

    /**
     * Returns a view on the same stream that prints only warnings and errors: info, success,
     * plain lines and tables are dropped. Used by background work (auto-refresh) whose progress
     * narration would otherwise flood the server log.
     */
    public ConsoleOutput quiet() {
        ConsoleOutput q = new ConsoleOutput(out, colorsEnabled) {
            @Override public void printSuccess(String message) {}
            @Override public void printInfo(String message) {}
            @Override public void printCyan(String message) {}
            @Override public void printSourceCode(String message) {}
            @Override public void print(String message) {}
            @Override public void println(String message) {}
            @Override public void println() {}
            @Override public void printf(String format, Object... args) {}
            @Override public void printBanner(String title) {}
            @Override public void printTable(List<TableColumn> columns, List<TableRow> rows, String summary) {}
            @Override public void printTable(List<TableColumn> columns, List<TableRow> rows) {}
        };
        q.setOutputMode(outputMode);
        q.setPlainMaxWidth(plainMaxWidth);
        q.setOutputWidthProvider(widthProvider);
        q.setStatusListener(statusListener);
        return q;
    }

    /**
     * Prints a plain message without any formatting.
     */
    public void print(String message) {
        out.print(message);
    }

    /**
     * Prints a plain message with a newline.
     */
    public void println(String message) {
        out.println(message);
    }

    /**
     * Prints a blank line. Suppressed in plain mode.
     */
    public void println() {
        if (outputMode == OutputMode.PLAIN) return;
        out.println();
    }

    /**
     * Prints a formatted string (like {@link PrintStream#printf}) followed by a newline.
     */
    public void printf(String format, Object... args) {
        out.println(String.format(format, args));
    }

    // ==================== Raw ANSI Access (for migration) ====================

    /**
     * Returns the raw GREEN color code (for backward compatibility during migration).
     */
    public String getGreenCode() {
        return colorsEnabled ? GREEN : "";
    }

    /**
     * Returns the raw YELLOW color code (for backward compatibility during migration).
     */
    public String getYellowCode() {
        return colorsEnabled ? YELLOW : "";
    }

    /**
     * Returns the raw CYAN color code (for backward compatibility during migration).
     */
    public String getCyanCode() {
        return colorsEnabled ? CYAN : "";
    }

    /**
     * Returns the raw BLUE color code (for backward compatibility during migration).
     */
    public String getBlueCode() {
        return colorsEnabled ? BLUE : "";
    }

    /**
     * Returns the raw RED color code (for backward compatibility during migration).
     */
    public String getRedCode() {
        return colorsEnabled ? RED : "";
    }

    /**
     * Returns the raw BOLD code (for backward compatibility during migration).
     */
    public String getBoldCode() {
        return colorsEnabled ? BOLD : "";
    }

    /**
     * Returns the raw RESET code (for backward compatibility during migration).
     */
    public String getResetCode() {
        return colorsEnabled ? RESET : "";
    }

    /**
     * Prints progress information in the format "current/total".
     */
    public void printProgress(int current, int total) {
        println("  " + current + "/" + total);
    }

    // ==================== Table Printing ====================

    /**
     * Table column configuration
     */
    public static class TableColumn {
        private final String header;
        private final int maxWidth;

        public TableColumn(String header, int maxWidth) {
            this.header = header;
            this.maxWidth = maxWidth;
        }

        public String getHeader() {
            return header;
        }

        public int getMaxWidth() {
            return maxWidth;
        }
    }

    /**
     * Table data row
     */
    public static class TableRow {
        private final List<String> values;

        public TableRow(List<String> values) {
            this.values = values;
        }

        public List<String> getValues() {
            return values;
        }
    }

    /**
     * Prints a formatted table with headers and rows.
     *
     * @param columns List of column configurations (header and max width)
     * @param rows List of table rows
     * @param summary Optional summary text to print after the table (can be null)
     */
    public void printTable(List<TableColumn> columns, List<TableRow> rows, String summary) {
        new ConsoleTables(this).print(columns, rows, summary);
    }

    /**
     * Prints a formatted table without a summary.
     */
    public void printTable(List<TableColumn> columns, List<TableRow> rows) {
        printTable(columns, rows, null);
    }

}
