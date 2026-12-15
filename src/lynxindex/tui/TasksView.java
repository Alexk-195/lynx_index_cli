// @file_purpose Tasks view of the TUI (F5/Alt+5): request scheduler list of both lanes (running, queued with position, finished) with origin PROMPT/MCP/AUTO, elapsed time, live progress and errors; cancel/remove with confirmation; auto-refresh schedule (interval or cron, last run, next run, progress) with refresh-now and pause/resume per row
// @keywords TasksView RequestScheduler fromRuntime onKey cancelSelected togglePause refreshSelected auto_refresh_set Ctrl+R tui-tasks-loader
package lynxindex.tui;

import lynxindex.AppRuntime;
import lynxindex.AutoRefreshScheduler;
import lynxindex.CommandLane;
import lynxindex.Log;
import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Request;
import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import lynxindex.PN;

/**
 * The Tasks view (ticket 1967, parent #1960): the background work of this process.
 *
 * <p><b>Requests</b> (top table): every request of the {@link RequestScheduler}, both lanes, every
 * origin (PROMPT, MCP, AUTO = auto-refresh): running first, then queued in dispatch order with their
 * position ({@code queued #2}), then the finished ones (newest first, from the bounded history).
 * Cells: {@link TasksRequestRows}. Enter opens the newest output lines of the selected request
 * ({@link TasksOutputPanel}).
 *
 * <p><b>Auto-refresh</b> (bottom table): the schedule rows (source, interval or cron, last run and status,
 * next run, a running run's progress; {@link TasksScheduleRows}) and whether the scheduler runs in
 * this process. Loaded on the view's own loader thread in short read units when the view is
 * entered, every few seconds while it is shown, and on Ctrl+R.
 *
 * <p><b>Keys.</b> Tab switches between the two tables; Up/Down/PgUp/PgDn select. On a request:
 * {@code c}, Del or Ctrl+X removes a queued request at once and asks before cancelling a running one
 * (cooperative: a command that cannot stop runs to its end). On a schedule row: {@code r} refreshes
 * its source now ({@code refresh --source <name>} as a PROMPT request, visible in the list) and
 * {@code p} pauses or resumes the row ({@code auto_refresh_set --id N --enabled false|true}). The
 * {@link AutoRefreshScheduler} itself has no pause, so pausing is per row.
 */
public class TasksView implements View {

    private static final Logger LOG = Log.get("tui");
    /** The schedule is reloaded this often while the view is shown. */
    static final long RELOAD_MS = 3_000;
    /** How long an action message stays in the summary line. */
    static final long FLASH_MS = 6_000;

    /** Runs a command line as a PROMPT request (may throw {@link RequestScheduler.RequestRejectedException}). */
    public interface Submitter {
        Request submit(String commandLine);
    }

    /** One schedule row with its source name. */
    public record ScheduleRow(String source, SourcesModel.Schedule schedule) {}

    private final Supplier<RequestScheduler> scheduler;
    private final Submitter submitter;
    private final SourcesModel.Loader loader;
    private final TasksRequestRows requestRows;
    private final TasksScheduleRows scheduleRows;
    private final ExecutorService executor;
    private final AtomicBoolean loading = new AtomicBoolean();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private volatile TuiApp app;
    private volatile List<ScheduleRow> schedule = List.of();
    private volatile String loadError;
    private volatile long loadedAtMs;
    private volatile boolean loadedOnce;

    private boolean active;
    private boolean scheduleFocus;
    private long selectedId = -1;
    private int selectedRow;
    private int top;
    private int pageRows = 5;
    private boolean details;
    private String flash;
    private long flashAt;
    private Request pendingReload;
    private DialogOverlay lastDialog;
    private Consumer<DialogOverlay> dialogSink;

    /**
     * @param scheduler          the request scheduler (null or a supplier of null: no requests)
     * @param submitter          runs action command lines (null: actions are off)
     * @param loader             schedule rows ({@link SourcesModel.Loader#sources()}; null: no schedule)
     * @param autoRefreshRunning whether the auto-refresh scheduler runs in this process
     * @param tickIntervalS      its check interval in seconds
     */
    public TasksView(Supplier<RequestScheduler> scheduler, Submitter submitter, SourcesModel.Loader loader,
                     BooleanSupplier autoRefreshRunning, long tickIntervalS) {
        this.scheduler = scheduler == null ? () -> null : scheduler;
        this.submitter = submitter;
        this.loader = loader;
        this.requestRows = new TasksRequestRows(this.scheduler, this::rowById);
        this.scheduleRows = new TasksScheduleRows(autoRefreshRunning == null ? () -> false : autoRefreshRunning, tickIntervalS);
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tui-tasks-loader");
            t.setDaemon(true);
            return t;
        });
    }

    /** The view of a started runtime: its scheduler, PROMPT submits, the schedule from the DB. */
    public static TasksView fromRuntime(AppRuntime runtime) {
        return new TasksView(() -> {
            try {
                return runtime.getRequestScheduler();
            } catch (RuntimeException closed) {
                return null;
            }
        }, line -> runtime.getCli().submit(RequestScheduler.Origin.PROMPT, line),
            new SourcesModel.DbLoader(runtime.getConfig()),
            () -> runtime.getAutoRefreshScheduler() != null && runtime.getAutoRefreshScheduler().isRunning(),
            AutoRefreshScheduler.DEFAULT_TICK_INTERVAL_MS / 1000);
    }

    /** Where confirm dialogs go (default: the attached app's view manager). */
    public void setDialogSink(Consumer<DialogOverlay> sink) {
        this.dialogSink = sink;
    }

    // ------------------------------------------------------------------ state (tests)

    /** The request rows in display order. */
    public List<Request> requests() {
        RequestScheduler s = scheduler.get();
        if (s == null) return List.of();
        return snapshotRequests(s);
    }

    /**
     * The non-atomic running + queued + history snapshot (three separate lock acquisitions, so a
     * request moving between lists can be missed). Protected so tests can simulate that window.
     */
    protected List<Request> snapshotRequests(RequestScheduler s) {
        List<Request> out = new ArrayList<>(s.running());
        out.addAll(s.queued(CommandLane.EXCLUSIVE));
        out.addAll(s.queued(CommandLane.READ));
        List<Request> h = s.history();
        for (int i = h.size() - 1; i >= 0; i--) out.add(h.get(i));
        // a request can move between the snapshots: keep its first appearance only
        List<Request> unique = new ArrayList<>(out.size());
        Set<Long> seen = new HashSet<>();
        for (Request r : out) if (seen.add(r.id())) unique.add(r);
        return unique;
    }

    public List<ScheduleRow> schedule() {
        return schedule;
    }

    public boolean scheduleFocused() {
        return scheduleFocus;
    }

    public boolean detailsOpen() {
        return details;
    }

    /** The selected request, or null. */
    public Request selected() {
        List<Request> rows = selectionRows();
        int i = indexOf(rows);
        return i < 0 ? null : rows.get(i);
    }

    /** The last confirm dialog this view asked for (tests). */
    public DialogOverlay lastDialog() {
        return lastDialog;
    }

    /** The current action message, or null. */
    public String flash() {
        return flash != null && System.currentTimeMillis() - flashAt < FLASH_MS ? flash : null;
    }

    // ------------------------------------------------------------------ loading

    /** Reloads the schedule on the loader thread (a request during a load is dropped: the next comes soon). */
    public void reload() {
        if (loader == null || !loading.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                List<ScheduleRow> rows = new ArrayList<>();
                for (SourcesModel.Source s : loader.sources()) {
                    for (SourcesModel.Schedule sc : s.schedules()) rows.add(new ScheduleRow(s.name(), sc));
                }
                rows.sort((a, b) -> Long.compare(a.schedule().id(), b.schedule().id()));
                schedule = List.copyOf(rows);
                loadError = null;
            } catch (Exception e) {
                LOG.log(Level.FINE, "schedule load failed", e);
                loadError = "database error: " + e.getMessage();
            } finally {
                loadedAtMs = System.currentTimeMillis();
                loadedOnce = true;
                loading.set(false);
                wake();
            }
        });
    }

    /** True while a load runs (tests). */
    public boolean isLoading() {
        return loading.get();
    }

    private void wake() {
        wakePending.set(true);
        TuiApp a = app;
        if (a != null) a.requestRender();
    }

    // ------------------------------------------------------------------ View

    @Override
    public String title() {
        return "Tasks";
    }

    @Override
    public void attach(TuiApp app) {
        this.app = app;
    }

    @Override
    public void onActivate() {
        active = true;
        reload();
    }

    @Override
    public void onDeactivate() {
        active = false;
        details = false;
    }

    @Override
    public boolean onTick() {
        boolean dirty = wakePending.getAndSet(false);
        if (pendingReload != null && pendingReload.state().isFinished()) {
            pendingReload = null;
            reload();
        }
        if (active && System.currentTimeMillis() - loadedAtMs > RELOAD_MS) reload();
        RequestScheduler s = scheduler.get();
        if (s != null) {
            int n = 0;
            for (RequestScheduler.Origin o : RequestScheduler.Origin.values()) n += s.activeCount(o);
            // spinner and elapsed time (also the status bar's running-task indicator of every view)
            if (n > 0) dirty = true;
        }
        return dirty || (flash != null && active);
    }

    @Override
    public List<String> statusHints() {
        List<String> h = new ArrayList<>();
        h.add("Tab " + (scheduleFocus ? "requests" : "schedule"));
        if (scheduleFocus) {
            h.add("r refresh now");
            h.add("p pause/resume");
        } else {
            h.add("c cancel");
            h.add(details ? "Esc close" : "Enter output");
        }
        h.add("Ctrl+R reload");
        return h;
    }

    @Override
    public boolean onKey(KeyEvent e) {
        switch (e.action()) {
            case TAB -> {
                scheduleFocus = !scheduleFocus;
                details = false;
            }
            case UP -> move(-1);
            case DOWN -> move(1);
            case PAGE_UP -> move(-Math.max(1, pageRows - 1));
            case PAGE_DOWN -> move(Math.max(1, pageRows - 1));
            case ENTER -> {
                if (!scheduleFocus && selected() != null) details = !details;
            }
            case ESC -> {
                if (!details) return false;
                details = false;
            }
            case CTRL_R -> reload();
            case DELETE, CTRL_X -> {
                if (!scheduleFocus) cancelSelected();
            }
            case CHAR -> {
                String c = e.sequence();
                if (!scheduleFocus && (c.equals("c") || c.equals("x"))) cancelSelected();
                else if (scheduleFocus && c.equals("r")) refreshSelected();
                else if (scheduleFocus && c.equals("p")) togglePause();
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean onMouse(MouseEvent e) {
        if (e.getType() != MouseEvent.Type.Wheel) return false;
        move(e.getButton() == MouseEvent.Button.WheelUp ? -3 : 3);
        return true;
    }

    private void move(int d) {
        if (scheduleFocus) {
            List<ScheduleRow> rows = schedule;
            selectedRow = Math.max(0, Math.min(rows.size() - 1, selectedRow + d));
            return;
        }
        List<Request> rows = selectionRows();
        if (rows.isEmpty()) return;
        int i = Math.max(0, Math.min(rows.size() - 1, Math.max(0, indexOf(rows)) + d));
        selectedId = rows.get(i).id();
    }

    /**
     * {@link #requests()} plus the remembered selected request when the non-atomic snapshot missed it
     * (it moved between the scheduler's lists during the read): it is looked up directly with
     * {@code find(id)} and put first, so a known {@code selectedId} never falls back to another row.
     * Without a {@code selectedId} the snapshot is returned unchanged.
     */
    private List<Request> selectionRows() {
        List<Request> rows = requests();
        RequestScheduler s = scheduler.get();
        if (s == null || selectedId < 0) return rows;
        for (Request r : rows) if (r.id() == selectedId) return rows;
        Request found = s.find(selectedId).orElse(null);
        if (found == null) return rows;
        List<Request> withSelected = new ArrayList<>(rows.size() + 1);
        withSelected.add(found);
        withSelected.addAll(rows);
        return withSelected;
    }

    /** The selected row's index: the remembered id, else the first row. */
    private int indexOf(List<Request> rows) {
        if (rows.isEmpty()) return -1;
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).id() == selectedId) return i;
        return 0;
    }

    private void say(String message) {
        flash = message;
        flashAt = System.currentTimeMillis();
    }

    private void showDialog(DialogOverlay d) {
        lastDialog = d;
        if (dialogSink != null) dialogSink.accept(d);
        else if (app != null) app.viewManager().showDialog(d);
    }

    /** Removes a queued request at once; asks before cancelling a running one. */
    void cancelSelected() {
        RequestScheduler s = scheduler.get();
        Request r = selected();
        if (s == null || r == null) return;
        switch (r.state()) {
            case QUEUED -> {
                if (s.cancel(r.id())) say("removed #" + r.id() + " from the queue");
            }
            case RUNNING -> {
                if (r.isCancelRequested()) {
                    say("#" + r.id() + ": cancel already requested");
                    return;
                }
                showDialog(DialogOverlay.confirm("Cancel request #" + r.id() + "?", () -> {
                    if (s.cancel(r.id())) say("cancel requested for #" + r.id() + " (stops at its next safe point)");
                }, Text.ellipsize(r.commandLine(), 60), "Commands that cannot stop run to their end."));
            }
            default -> say("#" + r.id() + " has already finished");
        }
    }

    private ScheduleRow selectedSchedule() {
        List<ScheduleRow> rows = schedule;
        if (rows.isEmpty()) return null;
        return rows.get(Math.max(0, Math.min(rows.size() - 1, selectedRow)));
    }

    private Request submit(String line) {
        if (submitter == null) {
            say("actions are not available here");
            return null;
        }
        try {
            Request r = submitter.submit(line);
            say("submitted #" + r.id() + ": " + line);
            selectedId = r.id();
            return r;
        } catch (RuntimeException e) {
            say("not submitted: " + e.getMessage());
            return null;
        }
    }

    void refreshSelected() {
        ScheduleRow row = selectedSchedule();
        if (row != null) submit(PN.refresh + " --source " + SourcesView.quote(row.source()));
    }

    void togglePause() {
        ScheduleRow row = selectedSchedule();
        if (row == null) return;
        Request r = submit(PN.auto_refresh_set + " --id " + row.schedule().id() + " --enabled " + !row.schedule().enabled());
        if (r != null) pendingReload = r;
    }

    private ScheduleRow rowById(long id) {
        for (ScheduleRow s : schedule) if (s.schedule().id() == id) return s;
        return null;
    }

    // ------------------------------------------------------------------ rendering

    @Override
    public List<AttributedString> render(int width, int height) {
        RequestScheduler s = scheduler.get();
        List<Request> rows = selectionRows();
        int sel = indexOf(rows);
        if (sel < 0) details = false;
        Instant now = Instant.now();
        long nowS = now.getEpochSecond();

        List<AttributedString> out = new ArrayList<>();
        out.add(TasksRequestRows.summary(rows, flash(), width));
        if (s == null) {
            out.add(Text.ellipsize(new AttributedString("  No request scheduler in this process (start the runtime with --config).", Text.DIM), width));
            return out;
        }

        // schedule section: title, header, rule, rows (at most a third of the screen, at least 1)
        List<ScheduleRow> sched = schedule;
        int schedRows = loader == null ? 0 : Math.max(1, Math.min(Math.max(1, sched.size()), Math.max(1, height / 3 - 3)));
        int schedBlock = loader == null ? 0 : schedRows + 4;
        List<AttributedString> panel = details && sel >= 0 ? TasksOutputPanel.render(requestRows, rows.get(sel), width, Math.max(5, height / 2)) : List.of();

        TableLayout t = new TableLayout(TasksRequestRows.columns(), width);
        out.add(t.header(width));
        out.add(TableLayout.rule(width));
        int tableRows = Math.max(1, height - out.size() - schedBlock - panel.size());
        pageRows = tableRows;
        if (rows.isEmpty()) {
            out.add(new AttributedString("  No requests yet. Commands from the prompt, MCP tool calls and auto-refresh runs appear here.", Text.DIM));
        } else {
            top = TableLayout.scrollTop(top, sel, rows.size(), tableRows);
            for (int i = top; i < rows.size() && i < top + tableRows; i++) {
                out.add(t.row(requestRows.cells(rows.get(i), now), !scheduleFocus && i == sel, width));
            }
        }
        fitTo(out, height - schedBlock - panel.size());
        out.addAll(panel);

        if (loader != null) {
            out.add(AttributedString.EMPTY);
            if (!sched.isEmpty()) selectedRow = Math.max(0, Math.min(sched.size() - 1, selectedRow));
            out.addAll(scheduleRows.section(sched, selectedRow, scheduleFocus, loadedOnce, loadError, schedRows, nowS, width));
        }
        while (out.size() > height) out.remove(out.size() - 1);
        out.replaceAll(l -> Text.ellipsize(l, width));
        return out;
    }

    /** Pads {@code out} with blank lines to {@code rows} lines, or cuts it to that (at least 1 line). */
    private static void fitTo(List<AttributedString> out, int rows) {
        while (out.size() < rows) out.add(AttributedString.EMPTY);
        while (out.size() > Math.max(1, rows)) out.remove(out.size() - 1);
    }

    /** Stops the loader thread. */
    public void close() {
        executor.shutdownNow();
    }
}
