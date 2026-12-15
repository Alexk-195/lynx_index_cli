// @file_purpose View framework of the terminal UI: active view selection by global keys, dialog stack, exit confirmation, frame layout with tab bar, content, overlays, prompt and status bar; F10 Exit in the tab bar
// @keywords ViewManager F1 helpTopic F9 F10 requestExit contentHeight FIXED_ROWS PROMPT_ROWS Frame overlay
package lynxindex.tui;

import lynxindex.LynxIndexCLI;
import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Owns the views and turns key events and the current state into frames (ticket 1964). Pure
 * logic, no terminal: {@link TuiApp} feeds it events on the event-loop thread and draws the
 * {@link Frame}s it renders. Not thread-safe except for the {@code volatile} getters.
 *
 * <p>Key routing: an open dialog first ({@link Overlay.KeyResult}); then the global keys (view
 * selection, F9 menu, F10 exit; F1 hands the Help view the active view's {@link View#helpTopic()});
 * then the active view. Keys the view leaves unconsumed: Ctrl+C
 * and Ctrl+D request exit. There is no view cycling and Tab always goes to the view.
 */
public final class ViewManager {

    /** A rendered screen: exactly {@code height} lines; {@code cursorRow < 0} hides the cursor. */
    public record Frame(List<AttributedString> lines, int cursorRow, int cursorColumn) {
        /** Frames are immutable values: the line list is copied and unmodifiable. */
        public Frame {
            lines = List.copyOf(lines);
        }

        /** The frame as plain text, one string per row (tests). */
        public List<String> plainLines() {
            List<String> out = new ArrayList<>(lines.size());
            for (AttributedString l : lines) out.add(l.toString());
            return out;
        }
    }

    /** Rows used by the bars: tab bar, status bar. */
    static final int FIXED_ROWS = 2;
    /** Extra rows for a view with a prompt: separator and prompt row. */
    static final int PROMPT_ROWS = 2;

    private final Map<ViewId, View> views;
    private final KeyBindings bindings;
    private final Supplier<ShellStatus> status;
    private final Deque<DialogOverlay> dialogs = new ArrayDeque<>();
    private volatile ViewId active = ViewId.SEARCH;
    private volatile boolean exitRequested;

    /**
     * @param views    one view per {@link ViewId}; a missing Help view is a {@link HelpView} without MCP
     *                 info, a missing Tasks view a {@link TasksView} without scheduler (#1967), other
     *                 missing ones get a {@link PlaceholderView}
     * @param bindings key names shown in the tab bar
     * @param status   status bar data, read once per frame
     */
    public ViewManager(Map<ViewId, View> views, KeyBindings bindings, Supplier<ShellStatus> status) {
        this.views = new EnumMap<>(ViewId.class);
        if (views != null) this.views.putAll(views);
        this.bindings = bindings == null ? KeyBindings.defaults() : bindings;
        this.views.computeIfAbsent(ViewId.HELP, id -> HelpView.standalone(this.bindings));
        this.views.computeIfAbsent(ViewId.TASKS, id -> new TasksView(null, null, null, null, 0));
        for (ViewId id : ViewId.values()) this.views.computeIfAbsent(id, ViewManager::placeholder);
        this.status = status == null ? () -> ShellStatus.NONE : status;
    }

    /** The default placeholder views of the shell. */
    public static View placeholder(ViewId id) {
        return switch (id) {
            case HELP -> HelpView.standalone(KeyBindings.defaults());
            case SEARCH -> new PlaceholderView("Search", "#1965", true);
            case SOURCES -> new PlaceholderView("Sources", "#1966", PlaceholderView.filterPrompt(), "filter");
            case MCP_LOG -> new PlaceholderView("MCP log", "#1966", PlaceholderView.filterPrompt(), "filter");
            case TASKS -> new TasksView(null, null, null, null, 0);
        };
    }

    // ------------------------------------------------------------------ state

    public ViewId activeId() {
        return active;
    }

    public View activeView() {
        return views.get(active);
    }

    public View view(ViewId id) {
        return views.get(id);
    }

    /** True once the shell should end (exit confirmed, or input closed). */
    public boolean exitRequested() {
        return exitRequested;
    }

    /** The top dialog, or {@code null}. */
    public DialogOverlay topDialog() {
        return dialogs.peek();
    }

    /** Makes {@code id} the active view. */
    public void select(ViewId id) {
        if (id == null || id == active) return;
        views.get(active).onDeactivate();
        active = id;
        views.get(id).onActivate();
    }

    /** Shows a dialog on top of everything (closed by its own keys). */
    public void showDialog(DialogOverlay d) {
        dialogs.push(d);
    }

    /**
     * F10 / Alt+0 / unconsumed Ctrl+C / the {@code exit} command: always asks first (ticket 3060),
     * with a different text while requests are running or queued. A second request while the
     * question is open does not stack another dialog.
     */
    public void requestExit() {
        DialogOverlay top = dialogs.peek();
        if (top != null && top.isConfirm()) return;
        int running = status.get().runningRequests();
        if (running <= 0) {
            showDialog(DialogOverlay.confirmWithEnter("Exit lynx_index?", () -> exitRequested = true, "Really exit?"));
            return;
        }
        showDialog(DialogOverlay.confirmWithEnter("Exit lynx_index?", () -> exitRequested = true,
            running + (running == 1 ? " request is" : " requests are") + " running or queued.",
            "Exit anyway?"));
    }

    /** Ends the shell without asking (input closed, stop from another thread). */
    public void forceExit() {
        exitRequested = true;
    }

    // ------------------------------------------------------------------ events

    /** Handles one key on the event-loop thread. */
    public void handleKey(KeyEvent e) {
        DialogOverlay d = dialogs.peek();
        if (d != null) {
            switch (d.onKey(e)) {
                case CONSUMED -> { return; }
                case CLOSE -> { dialogs.remove(d); return; }
                case CLOSE_AND_PASS -> dialogs.remove(d);
                case PASS -> { }
            }
        }
        KeyAction a = e.action();
        ViewId target = ViewId.forAction(a);
        if (target == ViewId.HELP) {
            // context-sensitive help (#2003/#1967): open on the command under the prompt cursor
            String topic = activeView().helpTopic();
            select(target);
            views.get(ViewId.HELP).showHelpTopic(topic);
            return;
        }
        if (target != null) {
            select(target);
            return;
        }
        if (a == KeyAction.MENU) {
            showDialog(DialogOverlay.message("Menu", "The " + bindings.primaryName(KeyAction.MENU)
                + " menu is not implemented yet."));
            return;
        }
        if (a == KeyAction.EXIT) {
            requestExit();
            return;
        }
        if (activeView().onKey(e)) return;
        if (a == KeyAction.CTRL_C || a == KeyAction.CTRL_D) requestExit();
    }

    /** Handles a mouse event (dialogs ignore the mouse). */
    public void handleMouse(MouseEvent e) {
        if (dialogs.isEmpty()) activeView().onMouse(e);
    }

    /** Timer tick; {@code true} = redraw needed. */
    public boolean tick() {
        boolean dirty = false;
        for (View v : views.values()) dirty |= v.onTick();
        return dirty;
    }

    // ------------------------------------------------------------------ rendering

    /** Content rows of the active view at this terminal height. */
    public int contentHeight(int height) {
        int reserved = FIXED_ROWS + (activeView().wantsPrompt() ? PROMPT_ROWS : 0);
        return Math.max(1, height - reserved);
    }

    /** Renders the whole screen at {@code width} x {@code height}. */
    public Frame render(int width, int height) {
        int w = Math.max(1, width);
        int h = Math.max(1, height);
        View v = activeView();
        boolean prompt = v.wantsPrompt();
        int ch = contentHeight(h);
        ShellStatus st = status.get();

        List<AttributedString> content = new ArrayList<>(ch);
        List<AttributedString> rendered = v.render(w, ch);
        for (int i = 0; i < ch; i++) {
            content.add(rendered != null && i < rendered.size() ? Text.fit(rendered.get(i), w) : AttributedString.EMPTY);
        }
        // The prompt is rendered first: it places the completion popup (word column, scroll).
        View.PromptLine pl = prompt ? v.prompt(w) : null;
        if (pl == null) pl = View.PromptLine.EMPTY;
        Overlay vo = v.overlay();
        if (vo != null) drawOverlay(content, vo, w);
        for (var it = dialogs.descendingIterator(); it.hasNext(); ) drawOverlay(content, it.next(), w);

        List<AttributedString> lines = new ArrayList<>(h);
        lines.add(tabBar(w));
        lines.addAll(content);
        int cursorRow = -1;
        int cursorCol = -1;
        if (prompt) {
            lines.add(separator(v.promptLabel(), w));
            lines.add(Text.fit(pl.line(), w));
            if (pl.cursorColumn() >= 0 && dialogs.isEmpty()) {
                cursorRow = lines.size() - 1;
                cursorCol = Math.min(pl.cursorColumn(), w - 1);
            }
        }
        lines.add(statusBar(v, st, w));
        // Tiny terminals: drop content rows (then the tab bar) until the bars fit.
        while (lines.size() > h) {
            int drop = lines.size() > FIXED_ROWS + (prompt ? PROMPT_ROWS : 0) ? 1 : 0;
            lines.remove(drop);
            if (cursorRow > 0) cursorRow--;
        }
        return new Frame(lines, cursorRow, cursorCol);
    }

    /** Draws an overlay box with its last line on the last content row. */
    static void drawOverlay(List<AttributedString> content, Overlay o, int w) {
        List<AttributedString> box = o.render(w, content.size());
        if (box == null || box.isEmpty()) return;
        int n = Math.min(box.size(), content.size());
        int boxWidth = 0;
        for (AttributedString b : box) boxWidth = Math.max(boxWidth, b.columnLength());
        int col = o.anchorColumn() < 0 ? Math.max(0, (w - boxWidth) / 2) : o.anchorColumn();
        int first = content.size() - n;
        for (int i = 0; i < n; i++) {
            AttributedString line = box.get(box.size() - n + i);
            content.set(first + i, Text.overlayAt(content.get(first + i), line, col, w));
        }
    }

    /**
     * Top bar: logo and one tab per view on the left, {@code v<VERSION>  F10 Exit} right-aligned
     * (tickets 3060, 3070). Narrow widths drop, in this order: the version, tabs from the right
     * (never the active tab), the {@code Exit} label (leaving {@code F10}), the logo, finally the
     * active tab. The key comes from the bindings.
     */
    AttributedString tabBar(int w) {
        String exitKey = keyLabel(bindings.primaryName(KeyAction.EXIT));
        String version = " v" + LynxIndexCLI.VERSION + " ";
        AttributedStyle versionStyle = Text.BAR.foreground(AttributedStyle.BRIGHT + AttributedStyle.BLACK);
        List<ViewId> all = List.of(ViewId.values());
        // candidates in preference order: {tabs shown, right variant (0 version+Exit, 1 Exit, 2 F10), logo}
        List<Object[]> cands = new ArrayList<>();
        cands.add(new Object[] {all, 0, true});
        List<ViewId> ids = new ArrayList<>(all);
        while (true) {
            cands.add(new Object[] {new ArrayList<>(ids), 1, true});
            if (ids.size() == 1) break;
            for (int i = ids.size() - 1; i >= 0; i--) {
                if (ids.get(i) != active) { ids.remove(i); break; }
            }
        }
        cands.add(new Object[] {List.of(active), 2, true});
        cands.add(new Object[] {List.of(active), 2, false});
        cands.add(new Object[] {List.of(), 2, false});
        for (Object[] c : cands) {
            @SuppressWarnings("unchecked") List<ViewId> tabs = (List<ViewId>) c[0];
            int variant = (Integer) c[1];
            boolean logo = (Boolean) c[2];
            AttributedStringBuilder b = new AttributedStringBuilder();
            if (logo) b.style(Text.BAR.foreground(208).bold()).append(" ◆ lynx_index ");
            for (ViewId id : tabs) {
                String key = keyLabel(bindings.primaryName(id.action()));
                b.style(Text.BAR).append(" ");
                b.style(id == active ? Text.TAB_ON : Text.TAB_OFF).append(" " + key + " " + views.get(id).title() + " ");
            }
            String ver = variant == 0 ? version : "";
            String label = variant == 2 ? "" : "Exit";
            int rightWidth = Text.width(ver) + exitKey.length() + (label.isEmpty() ? 0 : 1 + label.length()) + 2;
            int pad = w - b.columnLength() - rightWidth;
            if (pad >= 1 || (tabs.isEmpty() && !logo)) {
                b.style(Text.BAR);
                if (pad > 0) b.append(" ".repeat(pad));
                if (!ver.isEmpty()) b.style(versionStyle).append(ver);
                b.style(Text.BAR).append(" ");
                b.style(Text.HINT_KEY).append(label.isEmpty() ? exitKey : exitKey + " ");
                if (!label.isEmpty()) b.style(Text.HINT_LABEL).append(label);
                b.style(Text.BAR).append(" ");
                return Text.padLastStyle(Text.fit(b.toAttributedString(), w), w);
            }
        }
        throw new IllegalStateException();
    }

    /** {@code F1} stays {@code F1}; {@code Alt+1} is shown as {@code M-1}. */
    private static String keyLabel(String name) {
        return name.startsWith("Alt+") ? "M-" + name.substring(4) : name;
    }

    static AttributedString separator(String label, int w) {
        String l = label == null || label.isEmpty() ? "" : " " + label + " ";
        AttributedStringBuilder b = new AttributedStringBuilder().style(Text.DIM).append("━━")
            .style(Text.DIM.bold()).append(l)
            .style(Text.DIM).append("━".repeat(Math.max(0, w - 2 - Text.width(l))));
        return Text.fit(b.toAttributedString(), w);
    }

    /**
     * Status bar: view title and hints on the left, MCP port, database and source count on the
     * right. A running-task indicator follows the title when requests are running or queued
     * (#1967). Hints are dropped from the end first, then right-hand segments from the left
     * (the source count stays longest), then the indicator, then the result is cut with an ellipsis.
     */
    static AttributedString statusBar(View v, ShellStatus st, int w) {
        List<String> left = new ArrayList<>();
        left.add(v.title());
        // running-task indicator (#1967): in every view, kept while the view's hints are dropped
        String activity = st.activity() != null ? st.activity()
            : st.runningRequests() > 0 ? st.runningRequests() + " running" : null;
        if (activity != null) left.add(TuiFormat.spinner(250) + " " + activity);
        left.addAll(v.statusHints());
        List<String> right = new ArrayList<>();
        right.add(st.mcpPort() == null ? "mcp off" : "mcp :" + st.mcpPort());
        right.add("db: " + st.dbName());
        if (st.sourceCount() >= 0) right.add(st.sourceCount() + (st.sourceCount() == 1 ? " source" : " sources"));
        while (true) {
            String l = " " + String.join("  ", left) + " ";
            String r = " " + String.join(" ┃ ", right) + " ";
            int pad = w - Text.width(l) - Text.width(r);
            if (pad >= 0 || (left.size() <= 1 && right.size() <= 1)) {
                AttributedStringBuilder b = new AttributedStringBuilder().style(Text.BAR.bold()).append(" " + left.get(0))
                    .style(Text.BAR).append(l.substring(1 + left.get(0).length()));
                if (pad >= 0) b.append(" ".repeat(pad)).append(r);
                return Text.padLastStyle(Text.ellipsize(b.toAttributedString(), w), w);
            }
            if (left.size() > (activity != null ? 2 : 1)) left.remove(left.size() - 1);
            else if (!right.isEmpty() && (activity != null || right.size() > 1)) right.remove(0);
            else left.remove(1); // the activity goes last
        }
    }
}
