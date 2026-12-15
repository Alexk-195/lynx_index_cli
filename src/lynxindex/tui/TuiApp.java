// @file_purpose Terminal UI shell on JLine 3: opens the terminal (raw mode without ISIG, alternate screen, keypad mode, switchable mouse), runs the render-on-demand event loop and restores the terminal on every exit path
// @keywords TuiApp canRun enterRawMode ISIG enter_ca_mode keypad_xmit trackMouse PASTE_ON StdStreamCapture PasteReader LYNX_INDEX_PLAIN tui-restore
package lynxindex.tui;

import lynxindex.ConfigValues;
import lynxindex.Log;
import lynxindex.LynxIndexConfiguration;
import org.jline.keymap.BindingReader;
import org.jline.keymap.KeyMap;
import org.jline.terminal.Attributes;
import org.jline.terminal.MouseEvent;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.Display;
import org.jline.utils.InfoCmp.Capability;
import org.jline.utils.NonBlockingReader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The full-screen terminal shell (ticket 1964, parent #1960).
 *
 * <p><b>Terminal.</b> {@link #run()} enters raw mode, clears {@code ISIG} (Ctrl+C arrives as a key),
 * switches to the alternate screen, enables keypad mode and (switchable) mouse tracking. The
 * terminal is restored on every exit path: normal exit, exception, and JVM shutdown (SIGTERM, or
 * SIGINT sent from outside) through a shutdown hook. While the UI is up, the stderr log handler
 * is suspended and stray {@code System.out}/{@code System.err} writes are buffered (they would
 * corrupt the screen); the buffer is written to stderr after the terminal is restored.
 *
 * <p><b>Event loop.</b> One loop thread owns the {@link ViewManager} and the {@link Display}. An
 * input thread decodes keys with a JLine {@link KeyMap} and posts them; other threads post runtime
 * events with {@link #post(Runnable)}. The loop renders only when something changed: an event, a
 * resize (WINCH plus a size poll on every wake-up), or a timer tick a view asked to redraw for.
 * {@link Display} sends only the difference to the previous frame.
 */
public final class TuiApp {

    private static final Logger LOG = Log.get("tui");

    /** Minimum terminal size for the full-screen UI. */
    public static final int MIN_COLUMNS = 40;
    public static final int MIN_ROWS = 10;
    /** Environment variable forcing the plain fallback. */
    public static final String PLAIN_ENV = "LYNX_INDEX_PLAIN";

    /** Startup options. Plain mutable holder. */
    public static final class Options {
        public KeyBindings keys = KeyBindings.defaults();
        /** How long a lone Esc waits for the rest of a sequence (Esc+digit = Alt+digit). */
        public long keyTimeoutMs = KeyBindings.DEFAULT_KEY_TIMEOUT_MS;
        /** Two Esc presses within this time clear the prompt line ({@link LineEditor}). */
        public long doubleEscMs = LineEditor.DEFAULT_DOUBLE_ESC_MS;
        public boolean mouse = true;
        /** Bracketed paste (mode 2004): a paste arrives as one {@link KeyAction#PASTE} event and never submits. */
        public boolean bracketedPaste = true;
        /** Timer tick period. */
        public long tickMs = 250;
        /** Longest wait of the loop without events (bounds resize-poll latency). */
        public long pollMs = 100;
        /** Buffer stray System.out/System.err writes while the UI is up. */
        public boolean captureStdStreams = true;
        /** Restore the terminal from a JVM shutdown hook (SIGTERM). */
        public boolean shutdownHook = true;
        public Supplier<ShellStatus> status = () -> ShellStatus.NONE;
        /** Views to use; missing ones are placeholders. */
        public Map<ViewId, View> views = Map.of();

        /** Options from the {@code tui_*} config keys; a bad {@code tui_keys} falls back to defaults with a warning. */
        public static Options fromConfig(LynxIndexConfiguration config) {
            Options o = new Options();
            try {
                o.keys = KeyBindings.parse(config.tui_keys);
            } catch (IllegalArgumentException e) {
                LOG.warning(e.getMessage() + "; using default keys");
            }
            o.keyTimeoutMs = config.get_tui_key_timeout_ms();
            o.doubleEscMs = config.get_tui_double_esc_ms();
            o.mouse = config.get_tui_mouse();
            return o;
        }
    }

    private final Terminal terminal;
    private final boolean ownsTerminal;
    private final Options options;
    private final ViewManager manager;
    private final LinkedBlockingQueue<Runnable> events = new LinkedBlockingQueue<>();
    private final Object lock = new Object();

    private Display display;
    private Size size;
    private Attributes savedAttributes;
    private Thread inputThread;
    private Thread shutdownHook;
    private volatile boolean closing;
    private volatile boolean dirty = true;
    private boolean restored;
    private boolean started;
    private boolean mouseOn;
    private boolean pasteOn;
    private boolean cursorVisible = true;
    private boolean prevLogSuspended;
    private StdStreamCapture capture;
    private volatile ViewManager.Frame lastFrame;
    private volatile int frames;

    /**
     * @param terminal     the terminal to draw on
     * @param ownsTerminal close the terminal when the shell ends (system terminal); tests pass false
     */
    public TuiApp(Terminal terminal, boolean ownsTerminal, Options options) {
        this.terminal = terminal;
        this.ownsTerminal = ownsTerminal;
        this.options = options == null ? new Options() : options;
        this.manager = new ViewManager(this.options.views, this.options.keys, this.options.status);
        for (ViewId id : ViewId.values()) manager.view(id).attach(this);
    }

    /** Opens the system terminal (call {@link #canRun()} first). */
    public static TuiApp openSystem(Options options) throws IOException {
        // JLine rewrites the light box characters (U+2500 etc.) to ACS, which shows as "qqqq" in
        // tmux; with ACS disabled they become ASCII. The TUI draws with heavy ones, which pass through.
        System.setProperty("org.jline.utils.disableAlternateCharset", "true");
        Terminal t = TerminalBuilder.builder().system(true).build();
        return new TuiApp(t, true, options);
    }

    // ------------------------------------------------------------------ canRun

    /**
     * True when the full-screen UI can run here: a TTY on stdin/stdout, {@code TERM} set and not
     * {@code dumb}, {@value #PLAIN_ENV} unset, and a terminal of at least {@value #MIN_COLUMNS}x{@value #MIN_ROWS}.
     * Otherwise the caller uses the plain fallback ({@link PlainShell}).
     */
    public static boolean canRun() {
        boolean tty = lynxindex.Interactive.isTerminal();
        if (!canRun(System.getenv(), tty, MIN_COLUMNS, MIN_ROWS)) return false;
        try (Terminal t = TerminalBuilder.builder().system(true).dumb(true).build()) {
            if (Terminal.TYPE_DUMB.equals(t.getType()) || Terminal.TYPE_DUMB_COLOR.equals(t.getType())) return false;
            Size s = t.getSize();
            return canRun(System.getenv(), tty, s.getColumns(), s.getRows());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** The decision of {@link #canRun()} from its inputs (pure, for tests). */
    public static boolean canRun(Map<String, String> env, boolean tty, int columns, int rows) {
        if (!tty) return false;
        String plain = env.get(PLAIN_ENV);
        if (plain != null && !plain.isEmpty() && !plain.equals("0") && !plain.equalsIgnoreCase("false")) return false;
        String term = env.get("TERM");
        if (term == null || term.isBlank() || term.equals("dumb")) return false;
        return columns >= MIN_COLUMNS && rows >= MIN_ROWS;
    }

    // ------------------------------------------------------------------ public API (any thread)

    /** Runs {@code event} on the event-loop thread, then redraws. Thread-safe. */
    public void post(Runnable event) {
        events.add(event);
    }

    /** Asks for a redraw (e.g. new data a view reads directly). Thread-safe. */
    public void requestRender() {
        events.add(() -> { });
    }

    /** Ends the shell without asking. Thread-safe. */
    public void stop() {
        post(manager::forceExit);
    }

    /** Switches mouse tracking (off = normal terminal text selection). Thread-safe. */
    public void setMouseTracking(boolean on) {
        post(() -> applyMouse(on));
    }

    /** The view manager; touch it only from posted events (its volatile getters are safe anywhere). */
    public ViewManager viewManager() {
        return manager;
    }

    /** The last frame drawn (tests). */
    public ViewManager.Frame lastFrame() {
        return lastFrame;
    }

    /** Number of frames drawn so far (tests). */
    public int frameCount() {
        return frames;
    }

    /** True once the terminal has been restored. */
    public boolean isRestored() {
        synchronized (lock) {
            return restored;
        }
    }

    // ------------------------------------------------------------------ run

    /**
     * Sets up the terminal, runs the event loop until exit is requested or input ends, and
     * restores the terminal. Can run once.
     */
    public void run() throws IOException {
        synchronized (lock) {
            if (started) throw new IllegalStateException("TuiApp already ran");
            started = true;
        }
        try {
            setup();
            loop();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            restore();
            removeShutdownHook();
        }
    }

    private void setup() {
        if (options.shutdownHook) {
            shutdownHook = new Thread(this::restore, "tui-restore");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        }
        synchronized (lock) {
            savedAttributes = terminal.enterRawMode();
            Attributes raw = terminal.getAttributes();
            raw.setLocalFlag(Attributes.LocalFlag.ISIG, false); // Ctrl+C is a key, not SIGINT
            terminal.setAttributes(raw);
            terminal.puts(Capability.enter_ca_mode);
            terminal.puts(Capability.keypad_xmit);
            if (options.bracketedPaste) {
                terminal.writer().write(KeyBindings.PASTE_ON);
                pasteOn = true;
            }
            terminal.flush();
            applyMouse(options.mouse);
            prevLogSuspended = Log.isConsoleSuspended();
            Log.setConsoleSuspended(true);
            if (options.captureStdStreams) {
                capture = new StdStreamCapture();
                capture.start();
            }
            display = new Display(terminal, true);
            Size now = terminal.getSize();
            size = new Size(now.getColumns(), now.getRows());
            display.clear();
            display.resize(size.getRows(), size.getColumns());
        }
        terminal.handle(Terminal.Signal.WINCH, s -> requestRender());
        KeyMap<KeyAction> keyMap = options.keys.buildKeyMap(terminal, options.keyTimeoutMs);
        inputThread = new Thread(() -> readInput(keyMap), "tui-input");
        inputThread.setDaemon(true);
        inputThread.start();
    }

    private void loop() throws InterruptedException {
        long tickNs = TimeUnit.MILLISECONDS.toNanos(Math.max(10, options.tickMs));
        long nextTick = System.nanoTime() + tickNs;
        while (!manager.exitRequested()) {
            long wait = Math.min(options.pollMs, Math.max(1, TimeUnit.NANOSECONDS.toMillis(nextTick - System.nanoTime())));
            Runnable ev = events.poll(wait, TimeUnit.MILLISECONDS);
            while (ev != null) {
                runEvent(ev);
                dirty = true;
                ev = events.poll();
            }
            if (manager.exitRequested()) break;
            checkResize();
            long now = System.nanoTime();
            if (now - nextTick >= 0) {
                nextTick = now + tickNs;
                if (manager.tick()) dirty = true;
            }
            if (dirty) {
                dirty = false;
                render();
            }
        }
    }

    private void runEvent(Runnable ev) {
        try {
            ev.run();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "TUI event failed: " + e.getMessage(), e);
        }
    }

    private void checkResize() {
        Size now = terminal.getSize();
        if (now.equals(size)) return;
        size = new Size(now.getColumns(), now.getRows());
        synchronized (lock) {
            if (restored) return;
            display.clear();
            display.resize(size.getRows(), size.getColumns());
        }
        dirty = true;
    }

    private void handleKey(KeyEvent e) {
        if (e.action() == KeyAction.REPAINT) {
            synchronized (lock) {
                if (!restored) display.clear();
            }
            return;
        }
        manager.handleKey(e);
    }

    private void render() {
        ViewManager.Frame f = manager.render(size.getColumns(), size.getRows());
        synchronized (lock) {
            if (restored) return;
            boolean visible = f.cursorRow() >= 0;
            if (visible != cursorVisible) {
                terminal.puts(visible ? Capability.cursor_normal : Capability.cursor_invisible);
                cursorVisible = visible;
            }
            int pos = visible ? size.cursorPos(f.cursorRow(), f.cursorColumn()) : -1;
            // JLine's Display keeps the list it gets as its "old lines" and mutates it in place on
            // the next (scrolling) update. Hand it a copy: lastFrame is read by other threads and
            // must stay immutable.
            display.update(new ArrayList<>(f.lines()), pos);
            terminal.flush();
        }
        lastFrame = f;
        frames++;
    }

    private void applyMouse(boolean on) {
        synchronized (lock) {
            if (restored) return;
            if (on) {
                mouseOn = terminal.trackMouse(Terminal.MouseTracking.Normal);
            } else if (mouseOn) {
                terminal.trackMouse(Terminal.MouseTracking.Off);
                mouseOn = false;
            }
            terminal.flush();
        }
    }

    // ------------------------------------------------------------------ input thread

    private void readInput(KeyMap<KeyAction> keyMap) {
        BindingReader reader = new BindingReader(terminal.reader());
        try {
            while (!closing) {
                int c = reader.peekCharacter(100);
                if (c == NonBlockingReader.READ_EXPIRED) continue;
                if (c == NonBlockingReader.EOF) break;
                KeyAction a = reader.readBinding(keyMap, null, true);
                if (a == null) break;
                String seq = reader.getLastBinding();
                if (a == KeyAction.MOUSE) {
                    MouseEvent me = terminal.readMouseEvent(reader::readCharacter, seq);
                    post(() -> manager.handleMouse(me));
                } else if (a == KeyAction.PASTE) {
                    KeyEvent ev = new KeyEvent(KeyAction.PASTE, PasteReader.read(reader::readCharacter));
                    post(() -> handleKey(ev));
                } else {
                    KeyEvent ev = new KeyEvent(a, seq);
                    post(() -> handleKey(ev));
                }
            }
        } catch (Throwable t) {
            if (!closing) LOG.log(Level.WARNING, "TUI input failed: " + t.getMessage(), t);
        }
        if (!closing) post(manager::forceExit); // input closed (EOF): end the shell
    }

    // ------------------------------------------------------------------ restore

    /**
     * Restores the terminal (idempotent; also called from the shutdown hook): mouse off, keypad
     * off, main screen, cursor visible, saved attributes; then logging and std streams.
     */
    void restore() {
        synchronized (lock) {
            if (restored || savedAttributes == null) {
                restored = true;
                return;
            }
            restored = true;
            closing = true;
            try {
                if (mouseOn) terminal.trackMouse(Terminal.MouseTracking.Off);
                if (pasteOn) terminal.writer().write(KeyBindings.PASTE_OFF);
                terminal.puts(Capability.keypad_local);
                terminal.puts(Capability.exit_ca_mode);
                terminal.puts(Capability.cursor_normal);
                terminal.flush();
            } catch (RuntimeException e) {
                // keep going: the attributes matter most
            }
            try {
                terminal.setAttributes(savedAttributes);
            } catch (RuntimeException e) {
                // nothing left to do
            }
        }
        Thread in = inputThread;
        if (in != null && in != Thread.currentThread()) {
            try {
                in.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (capture != null) capture.restore();
        Log.setConsoleSuspended(prevLogSuspended);
        if (ownsTerminal) {
            try {
                terminal.close();
            } catch (IOException | RuntimeException e) {
                // ignore
            }
        }
    }

    private void removeShutdownHook() {
        if (shutdownHook == null) return;
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
        } catch (IllegalStateException e) {
            // JVM already shutting down: the hook runs restore(), which is idempotent
        }
        shutdownHook = null;
    }
}
