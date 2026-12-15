// @file_purpose Sources view of the TUI: table of indexed sources (files, chunks, last refresh, verify state, description) loaded off the render thread and cached, type-to-filter prompt, Up/Down selection, Enter detail panel (root dir, revision, size limit, auto-refresh rows) with refresh/verify/change_source actions prefilled into the Search prompt, Ctrl+R reload
// @keywords SourcesView filter prompt selection detail panel actions prefill refresh verify change_source Ctrl+R reload onActivate loader thread cached snapshot sourceCount verify state Meilisearch counts lazy no destructive keypress
package lynxindex.tui;

import org.jline.terminal.MouseEvent;
import org.jline.utils.AttributedString;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import lynxindex.PN;

/**
 * The Sources view (ticket 1966, parent #1960): one row per indexed source with its file and chunk
 * counts, the last auto-refresh run, a quick verify state (SQLite chunks against Meilisearch
 * documents) and the description.
 *
 * <p><b>Loading.</b> The data is read on a loader thread ({@link SourcesModel.Loader}), never on the
 * render thread, and cached: the table stays visible while a reload runs. A load reads the source
 * rows first (one short read unit), then the counts one source at a time, then, last and optional,
 * the Meilisearch counts; every step shows up as soon as it is there. A reload starts when the
 * view is entered (when the data is older than {@link #STALE_MS}) and on Ctrl+R.
 *
 * <p><b>Keys.</b> Typing filters (name, description, path; words are ANDed). Up/Down and PgUp/PgDn
 * move the selection, Enter opens the detail panel of the selected source. In the panel Left/Right
 * (or Tab) pick an action and Enter puts it into the Search prompt ({@code refresh --source x},
 * {@code verify --source x}, {@code change_source x }) and switches to Search: nothing runs from a
 * keypress here. Esc closes the panel.
 */
public final class SourcesView implements View {

    private static final Logger LOG = lynxindex.Log.get("tui");

    /** Data older than this is reloaded when the view is entered. */
    static final long STALE_MS = 5_000;
    /** The actions of the detail panel, in display order. */
    static final List<String> ACTIONS = List.of(PN.refresh, PN.verify, PN.change_source);

    private final SourcesModel.Loader loader;
    private final PromptWidget widget;
    private final Consumer<String> prefill;
    private final ExecutorService executor;
    private final AtomicBoolean loading = new AtomicBoolean();
    private final AtomicBoolean reloadPending = new AtomicBoolean();
    private final AtomicBoolean wakePending = new AtomicBoolean();

    private volatile SourcesModel.Snapshot snapshot = SourcesModel.Snapshot.EMPTY;
    private volatile TuiApp app;
    private volatile long loadedAtNanos;
    private volatile int sourceCount = -1;

    private String filter = "";
    /** Name of the selected source (kept across reloads and filter changes), or null. */
    private String selectedName;
    private int top;
    private int pageRows = 10;
    private boolean details;
    private int action;

    /**
     * @param loader  reads the data (on the view's own loader thread)
     * @param prefill puts a command line into the Search prompt (and nothing else), or null
     */
    public SourcesView(SourcesModel.Loader loader, Consumer<String> prefill) {
        this.loader = loader;
        this.prefill = prefill;
        this.widget = PromptWidget.filter(new LineEditor()).placeholder("type to filter by name, description or path");
        this.widget.onChange(t -> {
            filter = t;
            top = 0;
        });
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tui-sources-loader");
            t.setDaemon(true);
            return t;
        });
    }

    // ------------------------------------------------------------------ state (tests, status bar)

    public PromptWidget widget() {
        return widget;
    }

    /** The current snapshot (any thread). */
    public SourcesModel.Snapshot snapshot() {
        return snapshot;
    }

    /** Number of sources of the last load, {@code -1} before the first one (any thread; status bar). */
    public int sourceCount() {
        return sourceCount;
    }

    /** True while a load runs (any thread). */
    public boolean isLoading() {
        return loading.get();
    }

    /** The selected source, or null. */
    public SourcesModel.Source selected() {
        List<SourcesModel.Source> rows = visible();
        int i = selectedIndex(rows);
        return i < 0 ? null : rows.get(i);
    }

    /** True while the detail panel is open. */
    public boolean detailsOpen() {
        return details;
    }

    /** The command line the selected action would put into the Search prompt, or null. */
    public String actionLine() {
        SourcesModel.Source s = selected();
        if (s == null) return null;
        String name = quote(s.name());
        return switch (ACTIONS.get(action)) {
            case PN.refresh -> PN.refresh + " --source " + name;
            case PN.verify -> PN.verify + " --source " + name;
            default -> PN.change_source + " " + name + " ";
        };
    }

    /** The rows that pass the filter, in name order (event-loop thread). */
    public List<SourcesModel.Source> visible() {
        List<SourcesModel.Source> out = new ArrayList<>();
        String[] words = filter.trim().toLowerCase(Locale.ROOT).split("\\s+");
        for (SourcesModel.Source s : snapshot.sources()) {
            String hay = (s.name() + " " + (s.description() == null ? "" : s.description()) + " "
                + (s.path() == null ? "" : s.path())).toLowerCase(Locale.ROOT);
            boolean all = true;
            for (String w : words) if (!w.isEmpty() && !hay.contains(w)) all = false;
            if (all) out.add(s);
        }
        return out;
    }

    // ------------------------------------------------------------------ loading

    /** Starts a load on the loader thread (a request during a load runs once it ends). */
    public void reload() {
        if (!loading.compareAndSet(false, true)) {
            reloadPending.set(true);
            return;
        }
        executor.execute(this::load);
    }

    private void load() {
        try {
            do {
                reloadPending.set(false);
                loadOnce();
            } while (reloadPending.get());
        } finally {
            loading.set(false);
            if (reloadPending.getAndSet(false)) reload();
            wake();
        }
    }

    private void loadOnce() {
        SourcesModel.Snapshot prev = snapshot;
        List<SourcesModel.Source> rows;
        try {
            rows = new ArrayList<>(loader.sources());
        } catch (Exception e) {
            LOG.log(Level.FINE, "sources load failed", e);
            snapshot = new SourcesModel.Snapshot(prev.sources(), SourcesModel.Phase.DONE, prev.meiliState(),
                Instant.now(), "database error: " + e.getMessage());
            return;
        }
        // keep the previous counts on screen until the new ones arrive (no flicker to "…")
        for (int i = 0; i < rows.size(); i++) {
            SourcesModel.Source r = rows.get(i);
            for (SourcesModel.Source p : prev.sources()) {
                if (p.name().equals(r.name())) {
                    rows.set(i, r.withCounts(p.files(), p.chunks()).withMeili(p.meili()));
                    break;
                }
            }
        }
        sourceCount = rows.size();
        Instant at = Instant.now();
        snapshot = new SourcesModel.Snapshot(List.copyOf(rows), SourcesModel.Phase.COUNTING, prev.meiliState(), at, null);
        loadedAtNanos = System.nanoTime();
        wake();
        for (int i = 0; i < rows.size(); i++) {
            try {
                long[] c = loader.counts(rows.get(i));
                rows.set(i, rows.get(i).withCounts(c[0], c[1]));
            } catch (Exception e) {
                LOG.log(Level.FINE, "source count failed", e);
                rows.set(i, rows.get(i).withCounts(-1, -1));
            }
            snapshot = snapshot.with(rows, SourcesModel.Phase.COUNTING);
            wake();
        }
        snapshot = snapshot.with(rows, SourcesModel.Phase.MEILI);
        wake();
        SourcesModel.MeiliCounts m = loader.meili();
        for (int i = 0; i < rows.size(); i++) {
            Long n = m.counts() == null ? null : m.counts().getOrDefault(rows.get(i).name(), 0L);
            rows.set(i, rows.get(i).withMeili(n));
        }
        snapshot = new SourcesModel.Snapshot(List.copyOf(rows), SourcesModel.Phase.DONE, m.state(), at, null);
    }

    private void wake() {
        TuiApp a = app;
        if (a != null && wakePending.compareAndSet(false, true)) a.requestRender();
    }

    // ------------------------------------------------------------------ View

    @Override
    public String title() {
        return "Sources";
    }

    @Override
    public void attach(TuiApp app) {
        this.app = app;
    }

    @Override
    public void onActivate() {
        if (snapshot.loadedAt() == null || System.nanoTime() - loadedAtNanos > STALE_MS * 1_000_000L) reload();
    }

    @Override
    public boolean onTick() {
        return wakePending.getAndSet(false) || loading.get();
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
        return "filter sources";
    }

    @Override
    public List<String> statusHints() {
        List<String> h = new ArrayList<>();
        if (loading.get()) h.add("loading…");
        if (details) {
            h.add("←/→ action");
            h.add("Enter → Search prompt");
            h.add("Esc close");
        } else {
            h.add("↑/↓ select");
            h.add("Enter details");
        }
        h.add("Ctrl+R reload");
        return h;
    }

    @Override
    public boolean onKey(KeyEvent e) {
        List<SourcesModel.Source> rows = visible();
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
            case CTRL_R -> {
                reload();
                return true;
            }
            case ENTER -> {
                if (selectedIndex(rows) < 0) return true;
                if (!details) {
                    details = true;
                    action = 0;
                } else {
                    runAction();
                }
                return true;
            }
            case ESC -> {
                if (details) {
                    details = false;
                    return true;
                }
            }
            case LEFT, RIGHT, TAB -> {
                if (details) {
                    int d = e.action() == KeyAction.LEFT ? -1 : 1;
                    action = Math.floorMod(action + d, ACTIONS.size());
                    return true;
                }
            }
            default -> { }
        }
        if (widget.handle(e) != LineEditor.Result.NOT_HANDLED) {
            // the panel belongs to one source: close it when the filter hides that source
            if (details && visible().stream().noneMatch(r -> r.name().equals(selectedName))) details = false;
            return true;
        }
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

    private void move(List<SourcesModel.Source> rows, int delta) {
        if (rows.isEmpty()) return;
        int i = selectedIndex(rows);
        int n = Math.max(0, Math.min(rows.size() - 1, (i < 0 ? 0 : i) + delta));
        selectedName = rows.get(n).name();
    }

    /** The selected row: the remembered name if it is visible, else the first row; -1 when empty. */
    private int selectedIndex(List<SourcesModel.Source> rows) {
        if (rows.isEmpty()) return -1;
        if (selectedName != null) {
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).name().equals(selectedName)) return i;
        }
        return 0;
    }

    private void runAction() {
        String line = actionLine();
        if (line == null || prefill == null) return;
        prefill.accept(line);
        details = false;
        TuiApp a = app;
        if (a != null) a.viewManager().select(ViewId.SEARCH);
    }

    /** A source name as a command argument (quoted when it contains a space or quote). */
    static String quote(String name) {
        if (name.matches("[^\\s\"']+")) return name;
        return "\"" + name.replace("\"", "\\\"") + "\"";
    }

    // ------------------------------------------------------------------ rendering

    @Override
    public List<AttributedString> render(int width, int height) {
        SourcesModel.Snapshot snap = snapshot;
        List<SourcesModel.Source> rows = visible();
        int sel = selectedIndex(rows);
        if (sel >= 0) selectedName = rows.get(sel).name();
        if (details && sel < 0) details = false;

        List<AttributedString> out = new ArrayList<>();
        out.add(SourceTable.summary(snap, filter, loading.get(), rows.size(), width));

        List<AttributedString> panel = details && sel >= 0 ? SourceDetailPanel.render(rows.get(sel), snap, action, width, height) : List.of();
        int tableRows = Math.max(1, height - 3 - panel.size());

        TableLayout t = new TableLayout(SourceTable.columns(snap.sources()), width);
        out.add(t.header(width));
        out.add(TableLayout.rule(width));
        pageRows = tableRows;
        if (rows.isEmpty()) {
            String msg = snap.loadedAt() == null ? "  loading sources…"
                : snap.sources().isEmpty() ? "  No sources indexed. Add one with: " + PN.add_source + " <dir> --source <name>"
                : "  No source matches the filter.";
            out.add(new AttributedString(msg, Text.DIM));
        } else {
            top = TableLayout.scrollTop(top, sel, rows.size(), tableRows);
            long now = Instant.now().getEpochSecond();
            for (int i = top; i < rows.size() && i < top + tableRows; i++) {
                out.add(t.row(SourceTable.cells(rows.get(i), snap, now), i == sel, width));
            }
        }
        while (out.size() < height - panel.size()) out.add(AttributedString.EMPTY);
        while (out.size() > height - panel.size() && out.size() > 0) out.remove(out.size() - 1);
        out.addAll(panel);
        return out;
    }
}
