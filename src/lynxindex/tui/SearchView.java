// @file_purpose Search view of the TUI (default view): output pane with command blocks in submit order, bottom command prompt with history and Tab completion, prompt requests submitted through LynxIndexCLI.submit(PROMPT), queue strip with remove, Ctrl+C cancel, spinner and elapsed time in the status bar
// @keywords SearchView submit Origin.PROMPT SubmitOptions lineListener statusListener queued #N queue position queue strip Ctrl+X remove Alt+Up Alt+Down select Ctrl+C cancel second Ctrl+C quit Ctrl+D clear exit quit mouse welcome banner spinner elapsed maxQueued queue full RequestRejectedException
package lynxindex.tui;

import lynxindex.CapturedConsole;
import lynxindex.CapturedOutput;
import lynxindex.LynxIndexCLI;
import lynxindex.PromptInputHistory;
import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.State;
import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The default view of the TUI (ticket 1965, parent #1960): a scrollable {@link OutputPane} on top
 * and the command prompt ({@link PromptWidget} with history and Tab completion / help card) at the
 * bottom.
 *
 * <p><b>Submit.</b> Enter submits the line with {@link LynxIndexCLI#submit} as a
 * {@link RequestScheduler.Origin#PROMPT PROMPT} request (a multi-line paste submits each line in
 * order). The command is echoed into the pane as a header that shows its live state
 * ({@code queued #2}, a spinner with the elapsed time while running, then the duration, the exit
 * code, {@code failed} or {@code cancelled}), and its captured output follows the header. Blocks
 * stay in submit order even when read-lane commands finish out of order. The prompt stays editable
 * while requests run.
 *
 * <p><b>Queue.</b> The view's queued requests are listed in a strip directly above the prompt;
 * Alt+Up/Alt+Down (or Ctrl+Up/Ctrl+Down) select one, Ctrl+X removes the selected one from the
 * queue. At most {@code maxQueued} requests of this view wait at a time; another submit is refused
 * with a message (as is one the scheduler rejects because its lane queue is full).
 *
 * <p><b>Ctrl+C</b> asks the running requests of this view to cancel (commands that cannot stop run
 * to their end); a second Ctrl+C, or Ctrl+C with nothing running and an empty prompt, quits (the
 * shell asks first while requests are running or queued). With nothing running, Ctrl+C on a
 * non-empty prompt clears the line. Ctrl+D quits on an empty prompt.
 *
 * <p><b>View commands</b> (not sent to the scheduler): {@code exit} / {@code quit}, {@code clear}
 * (empties the pane) and {@code mouse on|off} (mouse capture; off = normal terminal selection).
 * Everything else, {@code help} included, runs as a command.
 *
 * <p>All methods run on the TUI event-loop thread; output and status arrive on scheduler workers and
 * only wake the loop.
 */
public final class SearchView implements View {

    /** Default limit of this view's queued (not yet running) requests. */
    public static final int DEFAULT_MAX_QUEUED = 16;
    private final LynxIndexCLI cli;
    private final PromptWidget widget;
    private final OutputPane pane;
    private final SearchQueue queue;
    private final int maxQueued;
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private volatile TuiApp app;
    private volatile int paneWidth = 100;
    /**
     * @param cli       runs the commands ({@link LynxIndexCLI#submit})
     * @param widget    the prompt row (its {@code onSubmit} handler is set here)
     * @param maxQueued limit of this view's queued requests
     */
    public SearchView(LynxIndexCLI cli, PromptWidget widget, int maxQueued) {
        this.cli = cli;
        this.widget = widget;
        this.maxQueued = Math.max(1, maxQueued);
        this.pane = new OutputPane();
        this.queue = new SearchQueue(cli.getRequestScheduler());
        widget.onSubmit(this::onSubmit);
        CapturedOutput welcome = new CapturedOutput();
        cli.printWelcome(new CapturedConsole(welcome, true, () -> paneWidth));
        welcome.flushPartial();
        pane.add(null, welcome, () -> true);
    }

    /**
     * The Search view with the configured history file, the {@code tui_*} key timings and Tab
     * completion of every registered command.
     */
    public static SearchView create(LynxIndexCLI cli, TuiApp.Options options) {
        TuiApp.Options o = options == null ? new TuiApp.Options() : options;
        PromptInputHistory history = cli.getConfig() == null ? new PromptInputHistory()
            : PromptInputHistory.fromConfig(cli.getConfig());
        LineEditor editor = new LineEditor(o.doubleEscMs, o.keyTimeoutMs, () -> System.nanoTime() / 1_000_000L);
        PromptWidget w = PromptWidget.withHistory(new HistoryLineEditor(editor, history))
            .placeholder("type a command (Tab completes, Up/Down history, Ctrl+R search, F1 help)")
            .completion(PlaceholderView.defaultCompleter(), PlaceholderView.defaultHelp());
        return new SearchView(cli, w, DEFAULT_MAX_QUEUED);
    }

    // ------------------------------------------------------------------ state (tests)

    public OutputPane pane() {
        return pane;
    }

    public PromptWidget widget() {
        return widget;
    }

    /** Requests of this view still queued or running (or finished since the last tick), in submit order. */
    public List<Request> activeRequests() {
        return queue.activeRequests();
    }

    /** This view's QUEUED requests in submit order (the queue strip). */
    public List<Request> queuedRequests() {
        return queue.queuedRequests();
    }

    /** The selected queue entry, or null when nothing is queued. */
    public Request selectedQueued() {
        return queue.selectedRequest();
    }

    /**
     * Puts {@code line} into the prompt without running it (an action picked in another view, e.g.
     * the Sources view's {@code refresh --source x}, ticket 1966). Event-loop thread.
     */
    public void prefill(String line) {
        widget.setText(line == null ? "" : line);
    }

    // ------------------------------------------------------------------ View

    @Override
    public String title() {
        return "Search";
    }

    @Override
    public void attach(TuiApp app) {
        this.app = app;
    }

    @Override
    public boolean wantsPrompt() {
        return true;
    }

    @Override
    public PromptLine prompt(int width) {
        return widget.render(width);
    }

    @Override
    public String promptLabel() {
        return "command";
    }

    @Override
    public Overlay overlay() {
        return widget.overlay();
    }

    @Override
    public String helpTopic() {
        return widget.helpTopic();
    }

    @Override
    public void onDeactivate() {
        widget.closePopup();
    }

    @Override
    public boolean onTick() {
        boolean dirty = wakePending.getAndSet(false);
        if (queue.isEmpty()) return dirty;
        queue.prune();
        return true; // spinner, elapsed time, queue positions
    }

    @Override
    public List<AttributedString> render(int width, int height) {
        paneWidth = Math.max(1, width);
        List<SearchQueue.Tracked> q = queue.queued();
        int strip = SearchQueue.stripRows(q.size(), height);
        int ph = Math.max(1, height - strip);
        List<AttributedString> out = new ArrayList<>(pane.render(width, ph));
        while (out.size() < ph) out.add(AttributedString.EMPTY);
        if (strip > 0) out.addAll(queue.strip(q, width, strip));
        return out;
    }

    @Override
    public List<String> statusHints() {
        List<String> h = new ArrayList<>();
        SearchQueue.Tracked run = null;
        int queuedCount = 0;
        for (SearchQueue.Tracked t : queue.active()) {
            State s = t.state();
            if (s == State.RUNNING && run == null) run = t;
            if (s == State.QUEUED) queuedCount++;
        }
        if (run != null) {
            String st = run.status == null ? "" : " " + AttributedString.fromAnsi(run.status).toString().trim();
            h.add(TuiFormat.spinner(100) + " " + Text.ellipsize(TuiFormat.firstLine(run.line), 30) + " " + TuiFormat.elapsed(run.request) + st);
        }
        if (queuedCount > 0) h.add(queuedCount + " queued");
        if (!pane.isFollowing()) h.add("scrolled");
        h.add(run != null ? "Ctrl+C cancel" : "Ctrl+C exit");
        if (queuedCount > 0) h.add("Ctrl+X remove");
        h.add("PgUp/PgDn scroll");
        h.add("Tab complete");
        return h;
    }

    @Override
    public boolean onKey(KeyEvent e) {
        boolean searching = widget.history() != null && widget.history().isSearching();
        switch (e.action()) {
            case PAGE_UP -> {
                pane.pageUp();
                return true;
            }
            case PAGE_DOWN -> {
                pane.pageDown();
                return true;
            }
            case CTRL_X -> {
                queue.removeSelected();
                return true;
            }
            case QUEUE_PREV, QUEUE_NEXT -> {
                queue.moveSelection(e.action() == KeyAction.QUEUE_PREV ? -1 : 1);
                return true;
            }
            case CTRL_C -> {
                if (!searching) return ctrlC();
            }
            case CTRL_D -> {
                return !widget.text().isEmpty(); // empty prompt: unconsumed, the shell quits
            }
            default -> { }
        }
        if (widget.handle(e) != LineEditor.Result.NOT_HANDLED) return true;
        // Ctrl+C / Ctrl+D stay unconsumed so the shell can quit with them.
        return e.action() == KeyAction.TAB || e.action() == KeyAction.CHAR;
    }

    @Override
    public boolean onMouse(MouseEvent e) {
        if (e.getType() == MouseEvent.Type.Wheel) {
            if (e.getButton() == MouseEvent.Button.WheelUp) pane.scrollBy(OutputPane.WHEEL_LINES);
            else if (e.getButton() == MouseEvent.Button.WheelDown) pane.scrollBy(-OutputPane.WHEEL_LINES);
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ submit

    /** Handles one submitted prompt line (Enter). */
    void onSubmit(String raw) {
        if (raw == null) return;
        for (String part : raw.split("\n")) {
            String line = part.trim();
            if (!line.isEmpty()) submitLine(line);
        }
    }

    private void submitLine(String line) {
        String[] words = line.split("\\s+");
        String word = words[0].toLowerCase();
        switch (word) {
            case "exit", "quit" -> {
                pane.add(() -> echo(line), null, () -> true);
                pane.scrollToBottom();
                TuiApp a = app;
                if (a != null) a.viewManager().requestExit();
                return;
            }
            case "clear" -> {
                if (words.length == 1) {
                    pane.clear();
                    return;
                }
            }
            case "mouse" -> {
                if (words.length == 2 && (words[1].equalsIgnoreCase("on") || words[1].equalsIgnoreCase("off"))) {
                    boolean on = words[1].equalsIgnoreCase("on");
                    TuiApp a = app;
                    if (a != null) a.setMouseTracking(on);
                    message(line, on ? "mouse capture on (wheel scrolls the output)"
                        : "mouse capture off (terminal text selection works; PgUp/PgDn scroll)", Text.DIM);
                    return;
                }
            }
            default -> { }
        }
        int waiting = queue.queued().size();
        if (waiting >= maxQueued) {
            message(line, "queue full: " + waiting + " commands are waiting; remove one with Ctrl+X or wait"
                + " (not run)", Text.BAD);
            return;
        }
        SearchQueue.Tracked t = new SearchQueue.Tracked(line);
        LynxIndexCLI.SubmitOptions o = new LynxIndexCLI.SubmitOptions();
        o.width = () -> paneWidth;
        o.colors = true;
        o.lineListener = l -> wake();
        o.statusListener = m -> {
            t.status = m;
            wake();
        };
        try {
            t.request = cli.submit(RequestScheduler.Origin.PROMPT, line, o);
        } catch (RequestScheduler.RequestRejectedException e) {
            message(line, "not run: " + e.getMessage(), Text.BAD);
            return;
        }
        queue.add(t);
        pane.add(() -> header(t), t.request.output(), () -> t.request.state().isFinished());
        pane.scrollToBottom();
    }

    /** Adds the echo of a line the view handled itself, followed by one message line. */
    private void message(String line, String text, AttributedStyle style) {
        CapturedOutput o = new CapturedOutput();
        o.stream().println(new AttributedString(text, style).toAnsi());
        o.flushPartial();
        pane.add(() -> echo(line), o, () -> true);
        pane.scrollToBottom();
    }

    /** Wakes the event loop for new output (coalesced: at most one pending wake-up). */
    private void wake() {
        TuiApp a = app;
        if (a != null && wakePending.compareAndSet(false, true)) a.requestRender();
    }

    // ------------------------------------------------------------------ queue / cancel

    /** Ctrl+C: cancel what runs, else clear a non-empty line, else let the shell quit. */
    private boolean ctrlC() {
        List<SearchQueue.Tracked> toCancel = new ArrayList<>();
        boolean running = false;
        for (SearchQueue.Tracked t : queue.active()) {
            if (t.state() != State.RUNNING) continue;
            running = true;
            if (!t.request.isCancelRequested()) toCancel.add(t);
        }
        if (!toCancel.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (SearchQueue.Tracked t : toCancel) {
                cli.getRequestScheduler().cancel(t.request.id());
                names.add(TuiFormat.firstLine(t.line));
            }
            pane.addLine(new AttributedString("Ctrl+C: cancelling " + String.join(", ", names)
                + " (a command that cannot stop runs to its end); Ctrl+C again to exit", Text.WARN).toAnsi());
            pane.scrollToBottom();
            return true;
        }
        if (!running && !widget.text().isEmpty()) {
            widget.clear();
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ rendering helpers

    /** The echo line of a submitted request with its live state. */
    private AttributedString header(SearchQueue.Tracked t) {
        Request r = t.request;
        AttributedStringBuilder b = new AttributedStringBuilder();
        b.append(echo(t.line));
        switch (r.state()) {
            case QUEUED -> {
                int pos = cli.getRequestScheduler().queuePosition(r.id());
                b.style(Text.WARN).append("  queued" + (pos > 0 ? " #" + pos : ""));
            }
            case RUNNING -> b.style(Text.CYAN).append("  " + TuiFormat.spinner(100) + " running " + TuiFormat.elapsed(r)
                + (r.isCancelRequested() ? " (cancelling)" : ""));
            case DONE -> {
                if (r.exitCode() == 0) b.style(Text.OK).append("  ✓ " + TuiFormat.elapsed(r));
                else b.style(Text.BAD).append("  exit " + r.exitCode() + " · " + TuiFormat.elapsed(r));
            }
            case FAILED -> b.style(Text.BAD).append("  ✗ failed · " + TuiFormat.elapsed(r));
            case CANCELLED -> b.style(Text.WARN).append("  cancelled" + (r.startedAt() != null ? " · " + TuiFormat.elapsed(r) : ""));
        }
        return b.toAttributedString();
    }

    private static AttributedString echo(String line) {
        return new AttributedStringBuilder().style(Text.ACCENT.bold()).append("> ")
            .style(AttributedStyle.DEFAULT.bold()).append(line.replace("\t", " "))
            .toAttributedString();
    }
}
