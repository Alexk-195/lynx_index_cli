// @file_purpose Request list of the TUI Search view: the requests it submitted (Tracked, in submit order), the queued subset, the queue selection (Alt+Up/Down, newest by default), removal of the selected queued request and the queue strip rendered above the prompt
// @keywords SearchQueue Tracked queued selection selectedIndex moveSelection removeSelected queue strip QUEUE_ROWS Ctrl+X remove Alt+Up Alt+Down RequestScheduler queuePosition
package lynxindex.tui;

import lynxindex.RequestScheduler;
import lynxindex.SchedulerBase.Request;
import lynxindex.SchedulerBase.State;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * The requests a {@link SearchView} submitted and not yet saw finished, plus the selection in its
 * queue strip (ticket 2190, extracted from SearchView). All methods run on the TUI event-loop
 * thread; {@link Tracked#request} and {@link Tracked#status} are volatile because the submit path
 * and the scheduler workers set them.
 */
final class SearchQueue {

    /** Queue entries shown above the prompt at most (plus the strip's title row). */
    static final int QUEUE_ROWS = 4;

    /** One submitted request of the view. */
    static final class Tracked {
        final String line;
        volatile Request request;
        /** Spinner/progress text the command reported, or null. */
        volatile String status;

        Tracked(String line) {
            this.line = line;
        }

        State state() {
            Request r = request;
            return r == null ? State.QUEUED : r.state();
        }
    }

    private final RequestScheduler scheduler;
    /** Requests of the view not yet seen finished, in submit order. */
    private final List<Tracked> active = new ArrayList<>();
    /** Selected queue entry (index into {@link #queued()}); -1 = the newest. */
    private int selected = -1;

    SearchQueue(RequestScheduler scheduler) {
        this.scheduler = scheduler;
    }

    List<Tracked> active() {
        return active;
    }

    boolean isEmpty() {
        return active.isEmpty();
    }

    /** Tracks a newly submitted request and selects the newest queue entry. */
    void add(Tracked t) {
        active.add(t);
        selected = -1;
    }

    /** Forgets the requests that finished. */
    void prune() {
        active.removeIf(t -> t.request != null && t.request.state().isFinished());
    }

    List<Request> activeRequests() {
        List<Request> out = new ArrayList<>();
        for (Tracked t : active) if (t.request != null) out.add(t.request);
        return out;
    }

    List<Tracked> queued() {
        List<Tracked> out = new ArrayList<>();
        for (Tracked t : active) if (t.request != null && t.request.state() == State.QUEUED) out.add(t);
        return out;
    }

    List<Request> queuedRequests() {
        List<Request> out = new ArrayList<>();
        for (Tracked t : queued()) out.add(t.request);
        return out;
    }

    /** The selected queue entry, or null when nothing is queued. */
    Request selectedRequest() {
        List<Tracked> q = queued();
        if (q.isEmpty()) return null;
        return q.get(selectedIndex(q.size())).request;
    }

    private int selectedIndex(int size) {
        return selected < 0 || selected >= size ? size - 1 : selected;
    }

    void moveSelection(int delta) {
        int n = queued().size();
        if (n == 0) return;
        selected = Math.max(0, Math.min(n - 1, selectedIndex(n) + delta));
        if (selected == n - 1) selected = -1;
    }

    /** Removes the selected queued request from the scheduler's queue. */
    void removeSelected() {
        List<Tracked> q = queued();
        if (q.isEmpty()) return;
        int i = selectedIndex(q.size());
        scheduler.remove(q.get(i).request.id());
        int left = q.size() - 1;
        selected = left == 0 || selected < 0 ? -1 : Math.min(i, left - 1);
    }

    /** Rows of the strip for {@code queuedCount} entries in a view of {@code height} rows (0 = no strip). */
    static int stripRows(int queuedCount, int height) {
        int strip = queuedCount == 0 ? 0 : Math.min(queuedCount, QUEUE_ROWS) + 1;
        return Math.min(strip, Math.max(0, height - 3));
    }

    /** The strip: a title row and the entries around the selection. */
    List<AttributedString> strip(List<Tracked> q, int width, int rows) {
        List<AttributedString> out = new ArrayList<>(rows);
        String title = " queued: " + q.size() + " · Ctrl+X remove selected · Alt+↑/↓ select ";
        out.add(Text.fit(new AttributedStringBuilder().style(Text.DIM).append("━━")
            .style(Text.WARN).append(title)
            .style(Text.DIM).append("━".repeat(Math.max(0, width - 2 - Text.width(title))))
            .toAttributedString(), width));
        int shown = rows - 1;
        if (shown <= 0) return out;
        int sel = selectedIndex(q.size());
        int from = Math.max(0, Math.min(sel - shown + 1, q.size() - shown));
        from = Math.max(0, Math.min(from, sel));
        for (int i = from; i < from + shown && i < q.size(); i++) {
            Tracked t = q.get(i);
            int pos = scheduler.queuePosition(t.request.id());
            String text = (i == sel ? " ▸ " : "   ") + "#" + (pos > 0 ? pos : "-") + "  " + TuiFormat.firstLine(t.line);
            AttributedString line = new AttributedString(text, i == sel ? Text.SELECTED : Text.DEFAULT);
            out.add(i == sel ? Text.pad(line, width, Text.SELECTED) : Text.fit(line, width));
        }
        return out;
    }
}
