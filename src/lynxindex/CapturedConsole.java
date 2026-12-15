// @file_purpose ConsoleOutput that writes into a CapturedOutput sink at a given pane width: tables kept structured, spinners as status callbacks.
// @keywords CapturedConsole getSink printTable setStatusListener IntSupplier CapturedOutput TableBlock
package lynxindex;

import java.util.List;
import java.util.function.IntSupplier;

/**
 * A {@link ConsoleOutput} for the TUI (ticket 1962): text goes into a {@link CapturedOutput}
 * line sink instead of {@code System.out}, tables are recorded as structured
 * {@link CapturedOutput.TableBlock}s (rendered at the current width, re-flowable later),
 * and spinners/progress are reported to the sink's status listener instead of writing
 * {@code \r} control sequences into the buffer.
 */
public class CapturedConsole extends ConsoleOutput {

    private final CapturedOutput sink;

    /**
     * @param sink          destination line sink
     * @param colorsEnabled whether ANSI colour codes are kept in the captured lines
     * @param width         supplier of the current pane width; {@code null} or {@code <= 0} = unlimited
     */
    public CapturedConsole(CapturedOutput sink, boolean colorsEnabled, IntSupplier width) {
        super(sink.stream(), colorsEnabled);
        this.sink = sink;
        setOutputWidthProvider(width);
        setStatusListener(sink::reportStatus);
    }

    /** The sink this console writes into. */
    public CapturedOutput getSink() {
        return sink;
    }

    @Override
    public void printTable(List<TableColumn> columns, List<TableRow> rows, String summary) {
        sink.addTable(new CapturedOutput.TableBlock(columns, rows, summary,
            getOutputMode(), areColorsEnabled(), getPlainMaxWidth()), getOutputWidth());
    }
}
