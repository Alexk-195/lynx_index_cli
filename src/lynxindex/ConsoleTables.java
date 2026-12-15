// @file_purpose Table rendering for ConsoleOutput: bordered decorated tables and pipe-separated plain tables
// @keywords table render ConsoleOutput TableColumn TableRow column widths separator header plain pipe escape truncate

package lynxindex;

import java.util.List;

/**
 * Renders tables on behalf of a {@link ConsoleOutput}. Output goes through the console's
 * overridable print methods (so a {@link ConsoleOutput#quiet()} view stays silent) and its
 * stream, output mode and plain-mode width limit.
 */
final class ConsoleTables {
    private final ConsoleOutput c;

    ConsoleTables(ConsoleOutput console) {
        this.c = console;
    }

    /** Prints a table with headers and rows, plus an optional summary line (may be null). */
    void print(List<ConsoleOutput.TableColumn> columns, List<ConsoleOutput.TableRow> rows, String summary) {
        if (rows.isEmpty()) {
            c.printYellow("No data to display");
            return;
        }

        if (c.getOutputMode() == ConsoleOutput.OutputMode.PLAIN) {
            printTablePlain(columns, rows, summary);
            return;
        }

        int[] columnWidths = calculateColumnWidths(columns, rows);
        boolean fitted = fitToWidth(columnWidths, c.getOutputWidth());

        // Print empty line before table
        c.println();

        // Print table
        printTableSeparator(columnWidths);
        printTableHeader(columns, columnWidths, fitted);
        printTableSeparator(columnWidths);
        printTableRows(rows, columnWidths);
        printTableSeparator(columnWidths);

        // Print summary if provided
        if (summary != null) {
            c.printSuccess(summary);
        }

        // Print empty line after table
        c.println();
    }

    /**
     * Escapes a pipe character in a cell value so the column count stays stable.
     */
    private static String escapePipe(String value) {
        return value.replace("|", "\\|");
    }

    /**
     * Plain-mode table renderer: pipe-separated header + data rows, no borders or whitespace padding.
     * Column width limits are ignored — values are printed in full.
     * Column values containing {@code |} are escaped as {@code \|}.
     */
    private void printTablePlain(List<ConsoleOutput.TableColumn> columns, List<ConsoleOutput.TableRow> rows, String summary) {
        StringBuilder header = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) header.append("|");
            header.append(escapePipe(columns.get(i).getHeader()));
        }
        c.getOut().println(header.toString());

        for (ConsoleOutput.TableRow row : rows) {
            List<String> values = row.getValues();
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < columns.size(); i++) {
                if (i > 0) sb.append("|");
                String value = i < values.size() ? values.get(i) : "";
                if (value.length() > c.getPlainMaxWidth()) value = value.substring(0, c.getPlainMaxWidth());
                sb.append(escapePipe(value));
            }
            c.getOut().println(sb.toString());
        }

        if (summary != null) {
            c.getOut().println(summary);
        }
    }

    /**
     * Calculate column widths based on headers and row data.
     */
    private int[] calculateColumnWidths(List<ConsoleOutput.TableColumn> columns, List<ConsoleOutput.TableRow> rows) {
        int[] widths = new int[columns.size()];

        // Start with header widths
        for (int i = 0; i < columns.size(); i++) {
            widths[i] = columns.get(i).getHeader().length();
        }

        // Expand based on row content
        for (ConsoleOutput.TableRow row : rows) {
            List<String> values = row.getValues();
            for (int i = 0; i < Math.min(values.size(), columns.size()); i++) {
                int maxAllowed = columns.get(i).getMaxWidth();
                int valueLen = Math.min(values.get(i).length(), maxAllowed);
                widths[i] = Math.max(widths[i], valueLen);
            }
        }

        // Apply max width limits
        for (int i = 0; i < columns.size(); i++) {
            widths[i] = Math.min(widths[i], columns.get(i).getMaxWidth());
        }

        return widths;
    }

    /** Narrowest a column is shrunk to; row truncation needs room for "...". */
    static final int MIN_FITTED_COLUMN_WIDTH = 3;

    /** Rendered width of a decorated table: "| a | b |" = sum(w + 3) + 1. */
    static int tableWidth(int[] widths) {
        int total = 1;
        for (int w : widths) total += w + 3;
        return total;
    }

    /**
     * Shrinks column widths in place (widest column first, one char at a time) until the table
     * fits {@code maxWidth}. No-op when {@code maxWidth <= 0} (unlimited) or the table already
     * fits. Columns never go below {@link #MIN_FITTED_COLUMN_WIDTH}, so a table with too many
     * columns may still overflow. Returns true if any column was shrunk.
     */
    static boolean fitToWidth(int[] widths, int maxWidth) {
        if (maxWidth <= 0) return false;
        boolean shrunk = false;
        while (tableWidth(widths) > maxWidth) {
            int widest = -1;
            for (int i = 0; i < widths.length; i++) {
                if (widths[i] > MIN_FITTED_COLUMN_WIDTH && (widest < 0 || widths[i] > widths[widest])) widest = i;
            }
            if (widest < 0) break;
            widths[widest]--;
            shrunk = true;
        }
        return shrunk;
    }

    /**
     * Print table header row. When the widths were fitted to the output width, headers longer
     * than their column are cut so the row keeps the table width.
     */
    private void printTableHeader(List<ConsoleOutput.TableColumn> columns, int[] widths, boolean fitted) {
        StringBuilder format = new StringBuilder("|");
        for (int width : widths) {
            format.append(" %-").append(width).append("s |");
        }

        String[] headers = columns.stream()
                .map(ConsoleOutput.TableColumn::getHeader)
                .toArray(String[]::new);
        if (fitted) {
            for (int i = 0; i < headers.length; i++) {
                if (headers[i].length() > widths[i]) headers[i] = headers[i].substring(0, widths[i]);
            }
        }

        c.println(String.format(format.toString(), (Object[]) headers));
    }

    /**
     * Print table separator line.
     */
    private void printTableSeparator(int[] widths) {
        StringBuilder sep = new StringBuilder("+");
        for (int width : widths) {
            sep.append("-".repeat(width+2)).append("+");
        }
        c.println(sep.toString());
    }

    /**
     * Print all table rows.
     */
    private void printTableRows(List<ConsoleOutput.TableRow> rows, int[] widths) {
        for (ConsoleOutput.TableRow row : rows) {
            printTableRow(row, widths);
        }
    }

    /**
     * Print a single table row.
     */
    private void printTableRow(ConsoleOutput.TableRow row, int[] widths) {
        List<String> values = row.getValues();

        // Build format string
        StringBuilder format = new StringBuilder("|");
        for (int width : widths) {
            format.append(" %-").append(width).append("s |");
        }

        // Prepare values with truncation
        String[] displayValues = new String[widths.length];
        for (int i = 0; i < widths.length; i++) {
            if (i < values.size()) {
                String value = values.get(i);
                if (value.length() > widths[i]) {
                    value = value.substring(0, widths[i] - 3) + "...";
                }
                displayValues[i] = value;
            } else {
                displayValues[i] = "";
            }
        }

        c.println(String.format(format.toString(), (Object[]) displayValues));
    }
}
