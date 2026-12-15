// @file_purpose Auto-refresh schedule table of the TUI Tasks view: section (title with scheduler running or off, check interval, row count, load error; header; visible rows scrolled to the selection; empty or loading message), columns, and the cells of one schedule row (id, source, folder, schedule (interval +git or cron), last run, next run paused/running/due/in Nm, status or live progress)
// @keywords TasksScheduleRows section title nextRun interval cron schedule cells columns auto-refresh
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import lynxindex.PN;

/**
 * The auto-refresh section of the Tasks view (ticket 2170, split out of {@link TasksView}): its
 * title line and the cells of one schedule row. Whether the scheduler runs is read live on every
 * call.
 */
final class TasksScheduleRows {

    private final BooleanSupplier autoRefreshRunning;
    private final long tickIntervalS;

    /**
     * @param autoRefreshRunning whether the auto-refresh scheduler runs in this process
     * @param tickIntervalS      its check interval in seconds
     */
    TasksScheduleRows(BooleanSupplier autoRefreshRunning, long tickIntervalS) {
        this.autoRefreshRunning = autoRefreshRunning;
        this.tickIntervalS = tickIntervalS;
    }

    static List<TableLayout.Col> columns() {
        return List.of(
            TableLayout.Col.right("ID", 3, 4, 9),
            TableLayout.Col.left("SOURCE", 6, 16, 10),
            TableLayout.Col.left("FOLDER", 6, 14, 2),
            TableLayout.Col.left("SCHEDULE", 6, 22, 6),
            TableLayout.Col.left("LAST RUN", 7, 9, 7),
            TableLayout.Col.left("NEXT RUN", 7, 12, 8),
            TableLayout.Col.flex("STATUS", 8, 30, 5));
    }

    /** The section title: scheduler state, row count and the load error (if any). */
    private AttributedString title(int rows, String loadError, int width) {
        AttributedStringBuilder b = new AttributedStringBuilder().style(Text.CYAN.bold()).append(" Auto-refresh");
        b.style(Text.DIM).append(" · ");
        if (autoRefreshRunning.getAsBoolean()) b.style(Text.OK).append("● scheduler running").style(Text.DIM).append(" (checks every " + tickIntervalS + "s)");
        else b.style(Text.WARN).append("○ scheduler off in this process").style(Text.DIM).append(" (start with --auto-refresh)");
        b.style(Text.DIM).append(" · " + rows + (rows == 1 ? " row" : " rows"));
        if (loadError != null) b.style(Text.BAD).append(" · " + loadError);
        return Text.ellipsize(b.toAttributedString(), width);
    }

    /** {@code 1h}, {@code 30m}, {@code 90s}. */
    static String interval(int s) {
        if (s % 3600 == 0) return s / 3600 + "h";
        if (s % 60 == 0) return s / 60 + "m";
        return s + "s";
    }

    /** Next run of a schedule row at {@code nowS} (epoch seconds). */
    String nextRun(SourcesModel.Schedule s, long nowS) {
        if (!s.enabled()) return "paused";
        if (s.progress() != null) return "running";
        long due = s.nextRunAt();
        if (due <= nowS) return autoRefreshRunning.getAsBoolean() ? "due (≤" + tickIntervalS + "s)" : "due";
        long in = due - nowS;
        return "in " + (in < 60 ? in + "s" : in < 3600 ? (in / 60) + "m" : in < 86_400 ? (in / 3600) + "h" + ((in / 60) % 60 > 0 ? (in / 60) % 60 + "m" : "") : (in / 86_400) + "d");
    }

    /** The cells of one schedule row, in {@link #columns()} order. */
    List<AttributedString> cells(SourcesModel.Schedule s, String source, long nowS) {
        List<AttributedString> c = new ArrayList<>();
        c.add(new AttributedString(String.valueOf(s.id()), Text.DIM));
        c.add(new AttributedString(source, Text.ACCENT));
        c.add(new AttributedString(s.folder() == null || s.folder().isEmpty() ? "(root)" : s.folder(), Text.DIM));
        c.add(new AttributedString((s.cron() != null ? "cron " + s.cron() : interval(s.intervalS())) + ("git".equals(s.updateType()) ? "+git" : "")));
        c.add(new AttributedString(s.lastRunAt() == null ? "never" : TableLayout.ago(nowS - s.lastRunAt()),
            s.lastRunAt() == null ? Text.DIM : AttributedStyle.DEFAULT));
        String next = nextRun(s, nowS);
        c.add(new AttributedString(next, next.equals("paused") ? Text.WARN : next.startsWith("running") ? Text.CYAN : AttributedStyle.DEFAULT));
        if (s.progress() != null) {
            c.add(new AttributedString("⟳ " + s.progress(), Text.CYAN));
        } else {
            String st = s.lastStatus() == null ? "-" : s.lastStatus();
            boolean bad = st.startsWith("error") || st.startsWith("fail") || st.contains("failed");
            c.add(new AttributedString(st, bad ? Text.BAD : st.startsWith("ok") ? Text.OK : st.startsWith("cancel") ? Text.WARN : Text.DIM));
        }
        return c;
    }

    /**
     * The section below the title: header, rule and the visible schedule rows (scrolled to keep
     * {@code selectedRow} in view), or the empty / loading message.
     */
    List<AttributedString> section(List<TasksView.ScheduleRow> sched, int selectedRow, boolean focused, boolean loadedOnce,
                                   String loadError, int maxRows, long nowS, int width) {
        List<AttributedString> out = new ArrayList<>();
        out.add(title(sched.size(), loadError, width));
        TableLayout st = new TableLayout(columns(), width);
        out.add(st.header(width));
        out.add(TableLayout.rule(width));
        if (sched.isEmpty()) {
            out.add(new AttributedString(loadedOnce ? "  No auto-refresh rows (" + PN.auto_refresh_add + " --source <name> --interval <s> | --cron \"<expr>\")." : "  loading…", Text.DIM));
        } else {
            int stop = TableLayout.scrollTop(0, selectedRow, sched.size(), maxRows);
            for (int i = stop; i < sched.size() && i < stop + maxRows; i++) {
                TasksView.ScheduleRow r = sched.get(i);
                out.add(st.row(cells(r.schedule(), r.source(), nowS), focused && i == selectedRow, width));
            }
        }
        return out;
    }
}
