// @file_purpose Shared text helpers of the TUI views: braille spinner frame for a given period, elapsed time of a scheduler request (Search view format 0.4s / 12s / 3m05s), duration formatting and first line of a multi-line command with the newline glyph
// @keywords TuiFormat spinner frame period elapsed formatDuration firstLine newline glyph braille Search view ViewManager TasksRequestRows
package lynxindex.tui;

import lynxindex.SchedulerBase.Request;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

/**
 * Small formatting helpers shared by the TUI views (ticket 2190). The spinner takes its frame period
 * as a parameter because the views animate at different speeds (100 ms in the Search view, 250 ms in
 * the status bar and the Tasks view). The Search view duration format ({@link #formatDuration}) is
 * intentionally different from the Tasks view one ({@code TasksRequestRows.duration}, with
 * {@code ms} and {@code h}); the two are not merged because both render on screen.
 */
public final class TuiFormat {

    private static final String[] SPINNER = {"⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"};

    private TuiFormat() {}

    /** The spinner frame for the current time; the frame advances every {@code periodMs} milliseconds. */
    public static String spinner(long periodMs) {
        return SPINNER[(int) ((System.currentTimeMillis() / periodMs) % SPINNER.length)];
    }

    /** Run time so far (running), or the duration (finished); empty while queued. */
    public static String elapsed(Request r) {
        Instant start = r.startedAt();
        if (start == null) return "";
        Instant end = r.finishedAt() != null ? r.finishedAt() : Instant.now();
        return formatDuration(Duration.between(start, end).toMillis());
    }

    /** {@code 0.4s}, {@code 12s}, {@code 3m05s}. */
    public static String formatDuration(long ms) {
        if (ms < 0) ms = 0;
        if (ms < 10_000) return String.format(Locale.ROOT, "%.1fs", ms / 1000.0);
        long s = ms / 1000;
        if (s < 60) return s + "s";
        return (s / 60) + "m" + String.format(Locale.ROOT, "%02d", s % 60) + "s";
    }

    /** The first line of a (possibly multi-line) command; a following line is marked with the newline glyph. */
    public static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl) + " " + PromptWidget.NEWLINE_GLYPH;
    }
}
