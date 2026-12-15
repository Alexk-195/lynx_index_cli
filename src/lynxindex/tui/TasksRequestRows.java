// @file_purpose Request-table cells of the TUI Tasks view: summary line (running, queued, finished, failed, active origins, action message), columns, state (spinner, queued position, done/failed/cancelled), origin colour, command (auto-refresh row with source), elapsed/wait/duration time and live progress text of a RequestScheduler request
// @keywords TasksRequestRows stateCell commandCell autoRow originStyle summary duration progress
package lynxindex.tui;

import lynxindex.CapturedOutput;
import lynxindex.CommandLane;
import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.State;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The cells of one row of the Tasks view's request table (ticket 2170, split out of {@link TasksView}).
 * TIME is the elapsed time of a running request, the wait of a queued one and the duration of a
 * finished one. PROGRESS is the command's live status, else its newest output line, for an
 * auto-refresh run the progress its schedule row records; a failed request shows its error.
 *
 * <p>Queue positions and schedule rows are looked up live on every call (the scheduler supplier and
 * the view's current schedule), never from a snapshot.
 */
final class TasksRequestRows {

    private static final Pattern AUTO_LABEL = Pattern.compile("auto-refresh-row-(\\d+)");

    private final Supplier<RequestScheduler> scheduler;
    private final LongFunction<TasksView.ScheduleRow> rowById;

    /**
     * @param scheduler the request scheduler (a supplier of null: no queue positions)
     * @param rowById   the current schedule row of an id, or null
     */
    TasksRequestRows(Supplier<RequestScheduler> scheduler, LongFunction<TasksView.ScheduleRow> rowById) {
        this.scheduler = scheduler;
        this.rowById = rowById;
    }

    static List<TableLayout.Col> columns() {
        return List.of(
            TableLayout.Col.right("ID", 3, 5, 9),
            TableLayout.Col.left("ORIGIN", 6, 6, 8),
            TableLayout.Col.left("LANE", 4, 4, 2),
            TableLayout.Col.left("STATE", 11, 12, 10),
            TableLayout.Col.left("COMMAND", 10, 34, 8),
            TableLayout.Col.right("TIME", 5, 7, 7),
            TableLayout.Col.flex("PROGRESS", 12, 40, 5));
    }

    /** {@code 950ms}, {@code 4.2s}, {@code 1m05s}, {@code 2h03m}. */
    static String duration(long ms) {
        if (ms < 0) return "-";
        if (ms < 1000) return ms + "ms";
        if (ms < 60_000) return String.format(Locale.ROOT, "%.1fs", ms / 1000.0);
        long s = ms / 1000;
        if (s < 3600) return String.format(Locale.ROOT, "%dm%02ds", s / 60, s % 60);
        return String.format(Locale.ROOT, "%dh%02dm", s / 3600, (s / 60) % 60);
    }

    private static long between(Instant a, Instant b) {
        return a == null || b == null ? -1 : Duration.between(a, b).toMillis();
    }

    /** Elapsed time of a running request, wait of a queued one, duration of a finished one. */
    static String time(Request r, Instant now) {
        return switch (r.state()) {
            case QUEUED -> duration(between(r.submittedAt(), now));
            case RUNNING -> duration(between(r.startedAt(), now));
            default -> duration(between(r.startedAt() != null ? r.startedAt() : r.submittedAt(), r.finishedAt()));
        };
    }

    private static String plain(String s) {
        return s == null ? null : AttributedString.fromAnsi(s).toString().trim();
    }

    /** The schedule row id of an auto-refresh request, or -1. */
    static long autoRow(Request r) {
        Matcher m = AUTO_LABEL.matcher(r.commandLine());
        return m.matches() ? Long.parseLong(m.group(1)) : -1;
    }

    private int queuePosition(Request r) {
        RequestScheduler s = scheduler.get();
        return s == null ? -1 : s.queuePosition(r.id());
    }

    /** The progress / result text of a request. */
    String progress(Request r) {
        CapturedOutput out = r.output();
        String last = out == null ? null : plain(out.lastLine());
        switch (r.state()) {
            case QUEUED -> {
                int pos = queuePosition(r);
                return "waiting" + (pos > 0 ? " (#" + pos + " in the " + r.lane().name().toLowerCase(Locale.ROOT) + " lane)" : "");
            }
            case RUNNING -> {
                String st = out == null ? null : plain(out.status());
                long row = autoRow(r);
                if (row >= 0) {
                    TasksView.ScheduleRow s = rowById.apply(row);
                    if (s != null && s.schedule().progress() != null) return s.schedule().progress();
                }
                if (st != null && !st.isEmpty()) return st;
                return last == null || last.isEmpty() ? (r.isCancelRequested() ? "cancelling…" : "running") : last;
            }
            case FAILED -> {
                Throwable t = r.error();
                return t != null && t.getMessage() != null ? t.getMessage() : last != null ? last : "failed";
            }
            case CANCELLED -> {
                return last != null ? last : "cancelled";
            }
            default -> {
                if (r.exitCode() != 0) return "exit " + r.exitCode() + (last != null ? ": " + last : "");
                return last != null ? last : "done";
            }
        }
    }

    private String commandCell(Request r) {
        long row = autoRow(r);
        if (row < 0) return r.commandLine();
        TasksView.ScheduleRow s = rowById.apply(row);
        return "auto-refresh row " + row + (s != null ? " (" + s.source() + ")" : "");
    }

    /** The STATE cell: spinner while running, queue position, done / exit / failed / cancelled. */
    AttributedString stateCell(Request r) {
        return switch (r.state()) {
            case RUNNING -> new AttributedString(TuiFormat.spinner(250)
                + (r.isCancelRequested() ? " cancelling" : " running"), r.isCancelRequested() ? Text.WARN : Text.CYAN);
            case QUEUED -> {
                int pos = queuePosition(r);
                yield new AttributedString("queued" + (pos > 0 ? " #" + pos : ""), Text.WARN);
            }
            case DONE -> r.exitCode() == 0 ? new AttributedString("✔ done", Text.OK)
                : new AttributedString("✘ exit " + r.exitCode(), Text.BAD);
            case FAILED -> new AttributedString("✘ failed", Text.BAD);
            case CANCELLED -> new AttributedString("⊘ cancelled", Text.WARN);
        };
    }

    private static AttributedStyle originStyle(RequestScheduler.Origin o) {
        return switch (o) {
            case MCP -> Text.CYAN;
            case PROMPT -> Text.ACCENT;
            case AUTO -> AttributedStyle.DEFAULT.foreground(AttributedStyle.MAGENTA);
        };
    }

    /** The cells of one request row, in {@link #columns()} order. */
    List<AttributedString> cells(Request r, Instant now) {
        List<AttributedString> c = new ArrayList<>();
        c.add(new AttributedString("#" + r.id(), Text.DIM));
        c.add(new AttributedString(r.origin().name(), originStyle(r.origin())));
        c.add(new AttributedString(r.lane() == CommandLane.EXCLUSIVE ? "excl" : "read", Text.DIM));
        c.add(stateCell(r));
        c.add(new AttributedString(commandCell(r)));
        c.add(new AttributedString(time(r, now), r.state() == State.RUNNING ? Text.CYAN : Text.DIM));
        String p = progress(r);
        AttributedStyle ps = switch (r.state()) {
            case FAILED -> Text.BAD;
            case RUNNING -> AttributedStyle.DEFAULT;
            case DONE -> r.exitCode() == 0 ? Text.DIM : Text.BAD;
            default -> Text.DIM;
        };
        c.add(new AttributedString(p.replace('\n', ' '), ps));
        return c;
    }

    /** The summary line above the table: running / queued / finished / failed counts, active origins, the action message. */
    static AttributedString summary(List<Request> rows, String flash, int width) {
        int running = 0;
        int queued = 0;
        int failed = 0;
        Map<RequestScheduler.Origin, Integer> byOrigin = new HashMap<>();
        for (Request r : rows) {
            if (r.state() == State.RUNNING) running++;
            else if (r.state() == State.QUEUED) queued++;
            else if (r.state() == State.FAILED || (r.state() == State.DONE && r.exitCode() != 0)) failed++;
            if (!r.state().isFinished()) byOrigin.merge(r.origin(), 1, Integer::sum);
        }
        AttributedStringBuilder b = new AttributedStringBuilder();
        b.style(running > 0 ? Text.CYAN.bold() : Text.ACCENT.bold()).append(" " + running).style(Text.DIM).append(" running · ")
            .style(queued > 0 ? Text.WARN.bold() : Text.ACCENT.bold()).append(String.valueOf(queued)).style(Text.DIM).append(" queued · ")
            .style(Text.ACCENT.bold()).append(String.valueOf(rows.size() - running - queued)).style(Text.DIM).append(" finished");
        if (failed > 0) b.style(Text.DIM).append(" · ").style(Text.BAD).append(failed + " failed");
        if (!byOrigin.isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (RequestScheduler.Origin o : RequestScheduler.Origin.values()) {
                Integer n = byOrigin.get(o);
                if (n != null) parts.add(o.name() + " " + n);
            }
            b.style(Text.DIM).append(" · active: " + String.join(", ", parts));
        }
        if (flash != null) b.style(Text.DIM).append(" · ").style(Text.WARN).append(flash);
        return Text.ellipsize(b.toAttributedString(), width);
    }
}
