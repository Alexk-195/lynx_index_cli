// @file_purpose MCP log view of the TUI: live list of HTTP MCP tool calls from the EventBus (time, client, tool, args summary, duration ms, status), follow-newest toggle, filter by tool/client/text, Enter detail panel with the redacted, truncated request and response summary, bounded history
// @keywords McpLogView EventBus McpCall Subscription snapshot live follow newest Ctrl+F filter tool: client: is:error detail panel request response summary redacted truncated bounded history MAX_ENTRIES dropped duration colour
package lynxindex.tui;

import lynxindex.EventBus;
import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The MCP log view (ticket 1966, parent #1960): every HTTP MCP {@code tools/call} of this process,
 * live, from the {@link EventBus} ({@link EventBus.McpCall} events, #1983).
 *
 * <p>The view subscribes once: the bus's ring buffer at that moment fills the list, live events
 * follow (no gap, no duplicate). Events arrive on the subscription's own thread, are queued and
 * moved into the list on the event-loop thread. The list keeps the newest {@link #DEFAULT_MAX_ENTRIES}
 * calls (bounded history).
 *
 * <p><b>Keys.</b> Typing filters: words match time, client, tool, arguments and error; {@code tool:x},
 * {@code client:x} restrict to one field, {@code is:error} / {@code is:ok} to the status. Up/Down and
 * PgUp/PgDn select a call (and pause following); Ctrl+F switches following the newest call on/off.
 * Enter opens the detail panel of the selected call (client, arguments, status, the start of the
 * response), Esc closes it. All text comes from the bus already redacted (tokens, API keys) and
 * truncated.
 */
public final class McpLogView implements View {

    /** Calls kept in the list. */
    public static final int DEFAULT_MAX_ENTRIES = 1000;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private final EventBus bus;
    private final int maxEntries;
    private final ArrayDeque<EventBus.McpCall> entries = new ArrayDeque<>();
    private final ConcurrentLinkedQueue<EventBus.McpCall> incoming = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private final PromptWidget widget;
    private EventBus.Subscription subscription;
    private volatile TuiApp app;

    private String filter = "";
    private boolean follow = true;
    /** seq of the selected call when not following, else ignored. */
    private long selectedSeq = -1;
    private int top;
    private int pageRows = 10;
    private boolean details;
    /** Calls that arrived (and pass the filter) while not following: the "N new" marker. */
    private int unseen;
    private long evicted;

    /**
     * @param bus        the bus to subscribe to (null: an always empty log)
     * @param maxEntries calls kept in the list
     */
    public McpLogView(EventBus bus, int maxEntries) {
        this.bus = bus;
        this.maxEntries = Math.max(1, maxEntries);
        this.widget = PromptWidget.filter(new LineEditor())
            .placeholder("type to filter (words, tool:<name>, client:<text>, is:error)");
        this.widget.onChange(t -> {
            filter = t;
            unseen = 0;
        });
        if (bus != null) {
            subscription = bus.subscribe(e -> {
                if (e instanceof EventBus.McpCall c) {
                    incoming.add(c);
                    wake();
                }
            });
            for (EventBus.Event e : subscription.snapshot()) if (e instanceof EventBus.McpCall c) add(c);
        }
    }

    public McpLogView(EventBus bus) {
        this(bus, DEFAULT_MAX_ENTRIES);
    }

    /** Stops the subscription (the view shows what it has). */
    public void close() {
        if (subscription != null) subscription.close();
    }

    // ------------------------------------------------------------------ state (tests)

    public PromptWidget widget() {
        return widget;
    }

    public boolean isFollowing() {
        return follow;
    }

    public boolean detailsOpen() {
        return details;
    }

    /** All calls kept, oldest first (event-loop thread; moves pending live events in first). */
    public List<EventBus.McpCall> entries() {
        drain();
        return List.copyOf(entries);
    }

    /** The calls that pass the filter, oldest first. */
    public List<EventBus.McpCall> visible() {
        drain();
        List<EventBus.McpCall> out = new ArrayList<>();
        for (EventBus.McpCall c : entries) if (matches(c, filter)) out.add(c);
        return out;
    }

    /** The selected call, or null. */
    public EventBus.McpCall selected() {
        List<EventBus.McpCall> rows = visible();
        int i = selectedIndex(rows);
        return i < 0 ? null : rows.get(i);
    }

    // ------------------------------------------------------------------ events

    private void wake() {
        TuiApp a = app;
        if (a != null && wakePending.compareAndSet(false, true)) a.requestRender();
    }

    /** Moves queued live events into the list (event-loop thread). */
    private void drain() {
        EventBus.McpCall c;
        while ((c = incoming.poll()) != null) {
            add(c);
            if (!follow && matches(c, filter)) unseen++;
        }
    }

    private void add(EventBus.McpCall c) {
        entries.addLast(c);
        while (entries.size() > maxEntries) {
            entries.removeFirst();
            evicted++;
        }
    }

    /** Filter: every word must match; {@code tool:}, {@code client:} and {@code is:} restrict the field. */
    static boolean matches(EventBus.McpCall c, String filter) {
        if (filter == null || filter.isBlank()) return true;
        String hay = (TIME.format(c.time()) + " " + nz(c.client()) + " " + c.tool() + " " + nz(c.argsSummary())
            + " " + nz(c.error())).toLowerCase(Locale.ROOT);
        for (String w : filter.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (w.startsWith("tool:")) {
                if (!c.tool().toLowerCase(Locale.ROOT).contains(w.substring(5))) return false;
            } else if (w.startsWith("client:")) {
                if (!nz(c.client()).toLowerCase(Locale.ROOT).contains(w.substring(7))) return false;
            } else if (w.equals("is:error") || w.equals("is:err") || w.equals("is:fail")) {
                if (c.ok()) return false;
            } else if (w.equals("is:ok")) {
                if (!c.ok()) return false;
            } else if (!hay.contains(w)) {
                return false;
            }
        }
        return true;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ------------------------------------------------------------------ View

    @Override
    public String title() {
        return "MCP log";
    }

    @Override
    public void attach(TuiApp app) {
        this.app = app;
    }

    @Override
    public boolean onTick() {
        boolean dirty = wakePending.getAndSet(false);
        if (!incoming.isEmpty()) {
            drain();
            dirty = true;
        }
        return dirty;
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
        return "filter log";
    }

    @Override
    public void onDeactivate() {
        details = false;
    }

    @Override
    public List<String> statusHints() {
        List<String> h = new ArrayList<>();
        h.add(follow ? "following" : "paused");
        h.add("Ctrl+F " + (follow ? "pause" : "follow"));
        h.add(details ? "Esc close" : "Enter details");
        h.add("↑/↓ select");
        return h;
    }

    @Override
    public boolean onKey(KeyEvent e) {
        List<EventBus.McpCall> rows = visible();
        switch (e.action()) {
            case UP -> {
                move(rows, -1);
                return true;
            }
            case DOWN -> {
                move(rows, 1);
                return true;
            }
            case PAGE_UP -> {
                move(rows, -Math.max(1, pageRows - 1));
                return true;
            }
            case PAGE_DOWN -> {
                move(rows, Math.max(1, pageRows - 1));
                return true;
            }
            case CTRL_F -> {
                setFollow(!follow, rows);
                return true;
            }
            case ENTER -> {
                if (selectedIndex(rows) >= 0) details = !details;
                return true;
            }
            case ESC -> {
                if (details) {
                    details = false;
                    return true;
                }
            }
            default -> { }
        }
        if (widget.handle(e) != LineEditor.Result.NOT_HANDLED) return true;
        return e.action() == KeyAction.TAB || e.action() == KeyAction.CHAR;
    }

    @Override
    public boolean onMouse(MouseEvent e) {
        if (e.getType() == MouseEvent.Type.Wheel) {
            move(visible(), e.getButton() == MouseEvent.Button.WheelUp ? -3 : 3);
            return true;
        }
        return false;
    }

    private void setFollow(boolean on, List<EventBus.McpCall> rows) {
        int i = selectedIndex(rows); // before the switch: pausing keeps the call now selected
        follow = on;
        unseen = 0;
        if (!on) selectedSeq = i < 0 ? -1 : rows.get(i).seq();
    }

    private void move(List<EventBus.McpCall> rows, int delta) {
        if (rows.isEmpty()) return;
        int i = selectedIndex(rows);
        int n = Math.max(0, Math.min(rows.size() - 1, i + delta));
        if (follow && n == rows.size() - 1) return; // already at the newest
        follow = false;
        selectedSeq = rows.get(n).seq();
        if (n == rows.size() - 1 && delta > 0) {
            follow = true; // moving down onto the newest call follows again
            unseen = 0;
        }
    }

    /** Following: the newest row; else the remembered call, or the nearest older one. */
    private int selectedIndex(List<EventBus.McpCall> rows) {
        if (rows.isEmpty()) return -1;
        if (follow || selectedSeq < 0) return rows.size() - 1;
        int best = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).seq() <= selectedSeq) best = i;
            else break;
        }
        return best;
    }

    // ------------------------------------------------------------------ rendering

    private static List<TableLayout.Col> columns() {
        return List.of(
            TableLayout.Col.left("TIME", 12, 12, 7),
            TableLayout.Col.left("CLIENT", 8, 24, 3),
            TableLayout.Col.left("TOOL", 8, 13, 10),
            TableLayout.Col.flex("ARGS", 12, 40, 6),
            TableLayout.Col.right("MS", 5, 7, 9),
            TableLayout.Col.left("STATUS", 6, 8, 8));
    }

    @Override
    public List<AttributedString> render(int width, int height) {
        List<EventBus.McpCall> rows = visible();
        int sel = selectedIndex(rows);
        if (sel < 0) details = false;
        List<AttributedString> panel = details ? detailPanel(rows.get(sel), width, height) : List.of();

        List<AttributedString> out = new ArrayList<>();
        out.add(summary(rows.size(), width));
        TableLayout t = new TableLayout(columns(), width);
        out.add(t.header(width));
        out.add(TableLayout.rule(width));
        int tableRows = Math.max(1, height - 3 - panel.size());
        pageRows = tableRows;
        if (rows.isEmpty()) {
            String msg = entries.isEmpty()
                ? (bus == null ? "  MCP is not running in this process." : "  No MCP tool calls yet. Calls to /mcp appear here live.")
                : "  No call matches the filter.";
            out.add(new AttributedString(msg, Text.DIM));
        } else {
            top = follow ? Math.max(0, rows.size() - tableRows) : TableLayout.scrollTop(top, sel, rows.size(), tableRows);
            for (int i = top; i < rows.size() && i < top + tableRows; i++) {
                out.add(t.row(cells(rows.get(i)), i == sel, width));
            }
        }
        while (out.size() < height - panel.size()) out.add(AttributedString.EMPTY);
        while (out.size() > height - panel.size() && !out.isEmpty()) out.remove(out.size() - 1);
        if (!follow && unseen > 0 && panel.isEmpty() && out.size() >= 4) {
            String m = " ↓ " + unseen + " new " + (unseen == 1 ? "call" : "calls") + " (Ctrl+F follow) ";
            out.set(out.size() - 1, Text.overlayAt(out.get(out.size() - 1),
                new AttributedString(m, Text.SELECTED), Math.max(0, width - Text.width(m) - 1), width));
        }
        out.addAll(panel);
        return out;
    }

    private AttributedString summary(int shown, int width) {
        AttributedStringBuilder b = new AttributedStringBuilder();
        int errors = 0;
        for (EventBus.McpCall c : entries) if (!c.ok()) errors++;
        b.style(Text.ACCENT.bold()).append(" " + (filter.isBlank() ? String.valueOf(entries.size()) : shown + " of " + entries.size()))
            .style(Text.DIM).append(entries.size() == 1 ? " call" : " calls");
        if (errors > 0) b.style(Text.DIM).append(" · ").style(Text.BAD).append(errors + (errors == 1 ? " error" : " errors"));
        if (!filter.isBlank()) b.style(Text.DIM).append(" · filter ").style(Text.CYAN).append(filter.trim());
        b.style(Text.DIM).append(" · ");
        if (follow) b.style(Text.OK).append("● following newest");
        else b.style(Text.WARN).append("‖ paused" + (unseen > 0 ? ", " + unseen + " new" : ""));
        long lost = evicted + (subscription == null ? 0 : subscription.dropped());
        b.style(Text.DIM).append(" · last " + maxEntries + " kept" + (lost > 0 ? ", " + lost + " older dropped" : ""));
        return Text.ellipsize(b.toAttributedString(), width);
    }

    private static List<AttributedString> cells(EventBus.McpCall c) {
        List<AttributedString> out = new ArrayList<>();
        out.add(new AttributedString(TIME.format(c.time()), Text.DIM));
        out.add(new AttributedString(shortClient(c.client())));
        out.add(new AttributedString(c.tool(), Text.ACCENT));
        String args = c.argsSummary() == null || c.argsSummary().isEmpty() ? "-" : c.argsSummary();
        out.add(new AttributedString(args, args.equals("-") ? Text.DIM : AttributedStyle.DEFAULT));
        out.add(new AttributedString(String.valueOf(c.durationMs()), durationStyle(c.durationMs())));
        out.add(c.ok() ? new AttributedString("✔ ok", Text.OK)
            : new AttributedString(c.error() != null && c.error().contains("busy") ? "✘ busy" : "✘ error", Text.BAD));
        return out;
    }

    /** Green below 100 ms, yellow below 1 s, red above. */
    static AttributedStyle durationStyle(long ms) {
        return ms < 100 ? Text.OK : ms < 1000 ? Text.WARN : Text.BAD;
    }

    /**
     * The client column: the User-Agent's product name (before {@code /}) and the address, e.g.
     * {@code claude-code@127.0.0.1}; the detail panel shows the full text.
     */
    public static String shortClient(String client) {
        if (client == null || client.isBlank()) return "-";
        String c = client.trim();
        String addr = null;
        int open = c.lastIndexOf('(');
        if (open >= 0 && c.endsWith(")")) {
            addr = c.substring(open + 1, c.length() - 1).trim();
            c = c.substring(0, open).trim();
        }
        String product = c.isEmpty() ? "" : c.split("\\s+")[0];
        int slash = product.indexOf('/');
        if (slash > 0) product = product.substring(0, slash);
        if (product.isEmpty()) return addr == null ? "-" : addr;
        return addr == null ? product : product + "@" + addr;
    }

    private List<AttributedString> detailPanel(EventBus.McpCall c, int width, int height) {
        int inner = Math.max(10, width - 4);
        int labelW = 10;
        int valueW = Math.max(4, inner - labelW);
        List<AttributedString> body = new ArrayList<>();
        body.add(field("time", DATE_TIME.format(c.time()) + "   duration " + c.durationMs() + " ms", labelW, inner, Text.BOX));
        body.add(field("client", nz(c.client()).isEmpty() ? "-" : c.client(), labelW, inner, Text.BOX));
        body.add(field("status", c.ok() ? "✔ ok" : "✘ " + (c.error() == null ? "error" : c.error()), labelW, inner,
            c.ok() ? Text.BOX.foreground(AttributedStyle.GREEN) : Text.BOX.foreground(AttributedStyle.RED)));
        List<String> args = TableLayout.wrap(c.argsSummary() == null || c.argsSummary().isEmpty() ? "-" : c.argsSummary(), valueW, 3);
        for (int i = 0; i < args.size(); i++) body.add(field(i == 0 ? "arguments" : "", args.get(i), labelW, inner, Text.BOX));
        // the response gets the rows that are left (keep the header and three table rows above)
        int maxBody = Math.max(4, height - 1 - 3 - 3 - 2);
        String head = c.responseChars() < 0 ? "no response (the call did not run)"
            : c.responseChars() + " chars" + (c.responseChars() > EventBus.MAX_RESPONSE
                ? ", first " + EventBus.MAX_RESPONSE + " shown" : "");
        body.add(field("response", head, labelW, inner, Text.BOX_DIM));
        if (c.response() != null && !c.response().isEmpty()) {
            int room = Math.max(1, maxBody - body.size() - 1);
            List<String> lines = TableLayout.wrap(c.response(), valueW, room + 1);
            boolean cut = lines.size() > room;
            for (int i = 0; i < Math.min(room, lines.size()); i++) {
                String l = lines.get(i);
                if (cut && i == room - 1) l = Text.ellipsize(l + " …", valueW);
                body.add(field("", l, labelW, inner, Text.BOX));
            }
        }
        body.add(new AttributedString("secrets (bearer token, API keys) are redacted; arguments and response are truncated · Esc close", Text.BOX_DIM));
        if (body.size() > maxBody) {
            List<AttributedString> cutBody = new ArrayList<>(body.subList(0, maxBody - 1));
            cutBody.add(body.get(body.size() - 1));
            body = cutBody;
        }
        List<AttributedString> out = new ArrayList<>();
        for (AttributedString l : Text.box("call " + c.tool(), body, inner)) out.add(Text.fit(l, width));
        return out;
    }

    private static AttributedString field(String label, String value, int labelW, int inner, AttributedStyle style) {
        AttributedStringBuilder b = new AttributedStringBuilder();
        b.style(Text.BOX_DIM).append(String.format(Locale.ROOT, "%-" + labelW + "s", label));
        b.style(style).append(value.replace('\n', ' '));
        return Text.ellipsize(b.toAttributedString(), inner);
    }
}
