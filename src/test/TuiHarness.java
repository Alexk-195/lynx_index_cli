// @file_purpose Shared JLine ExternalTerminal fixture for headless TUI tests: a TuiApp running on its own thread, fed through a pipe, with await helpers
// @keywords TuiHarness ExternalTerminal PipedOutputStream headless TuiApp await awaitFrame awaitView awaitEnd onLoop screenBytes options captureStdStreams test fixture
import lynxindex.tui.*;
import org.jline.terminal.Attributes;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.ExternalTerminal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** A TuiApp on an ExternalTerminal fed through a pipe, running on its own thread. */
public final class TuiHarness implements AutoCloseable {
    final PipedOutputStream keys = new PipedOutputStream();
    final ByteArrayOutputStream screen = new ByteArrayOutputStream();
    final Terminal terminal;
    final TuiApp app;
    final Thread thread;
    final Attributes before;
    volatile Throwable failure;

    TuiHarness(int cols, int rows, TuiApp.Options o) throws IOException {
        PipedInputStream in = new PipedInputStream(keys, 4096);
        terminal = new ExternalTerminal("tui-test", "xterm-256color", in, syncOut(screen), StandardCharsets.UTF_8);
        terminal.setSize(new Size(cols, rows));
        before = new Attributes(terminal.getAttributes());
        o.shutdownHook = false;
        if (o.pollMs == 100) o.pollMs = 20;
        app = new TuiApp(terminal, false, o);
        thread = new Thread(() -> {
            try {
                app.run();
            } catch (Throwable t) {
                failure = t;
            }
        }, "tui-test-loop");
        thread.start();
        await(() -> app.frameCount() > 0, "first frame");
    }

    private static OutputStream syncOut(ByteArrayOutputStream b) {
        return new OutputStream() {
            @Override public void write(int x) { synchronized (b) { b.write(x); } }
            @Override public void write(byte[] x, int off, int len) { synchronized (b) { b.write(x, off, len); } }
        };
    }

    String screenBytes() {
        synchronized (screen) {
            return screen.toString(StandardCharsets.UTF_8);
        }
    }

    void send(String s) throws IOException {
        keys.write(s.getBytes(StandardCharsets.UTF_8));
        keys.flush();
    }

    /** Runs {@code c} on the event-loop thread and returns its result. */
    <T> T onLoop(Callable<T> c) throws Exception {
        CompletableFuture<T> f = new CompletableFuture<>();
        app.post(() -> {
            try {
                f.complete(c.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        return f.get(5, TimeUnit.SECONDS);
    }

    void awaitView(ViewId id) {
        await(() -> app.viewManager().activeId() == id, "active view " + id);
    }

    /** Waits until a frame satisfying {@code test} has been drawn. */
    String awaitFrame(java.util.function.Predicate<String> test, String what) {
        String[] matched = new String[1];
        await(() -> {
            ViewManager.Frame f = app.lastFrame(); // one read: predicate and result see the same frame
            if (f == null) return false;
            String text = String.join("\n", f.plainLines());
            if (!test.test(text)) return false;
            matched[0] = text;
            return true;
        }, what);
        return matched[0];
    }

    /** Answers the exit question (ticket 3060) with Enter and waits for the dialog to be shown first. */
    void confirmExit() throws Exception {
        awaitFrame(f -> f.contains("Exit lynx_index?"), "exit question");
        send("\r");
    }

    void awaitEnd() throws InterruptedException {
        thread.join(5000);
        assertFalse(thread.isAlive(), "TUI loop still running");
        assertNull(failure, () -> "TUI failed: " + failure);
    }

    @Override
    public void close() throws Exception {
        if (thread.isAlive()) {
            app.stop();
            thread.join(5000);
        }
        try { keys.close(); } catch (IOException ignored) { }
        terminal.close();
    }


    /** Polls {@code cond} every 5 ms for up to 5 seconds, then fails. */
    static void await(BooleanSupplier cond, String what) {
        await(cond, what, 5);
    }

    /** Polls {@code cond} every 5 ms for up to {@code timeoutSeconds}, then fails. */
    static void await(BooleanSupplier cond, String what, int timeoutSeconds) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < end) {
            if (cond.getAsBoolean()) return;
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        fail("timed out waiting for " + what);
    }

    /** Default options for tests: no stdout/stderr capture. */
    static TuiApp.Options options() {
        TuiApp.Options o = new TuiApp.Options();
        o.captureStdStreams = false;
        return o;
    }
}
