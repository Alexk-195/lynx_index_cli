// @file_purpose Buffers stray System.out/System.err writes while the full-screen TUI is up (bounded, keeps the tail) and replays them to the original stderr after the terminal is restored
// @keywords StdStreamCapture System.setOut System.setErr stray stdout stderr BoundedBuffer TRUNCATED_MARKER DEFAULT_MAX_BYTES replay restore
package lynxindex.tui;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * Swaps {@code System.out} and {@code System.err} for a bounded in-memory buffer (writes would
 * corrupt the full-screen UI) and, on {@link #restore()}, puts the original streams back and writes
 * what was buffered to the original stderr. Used by {@link TuiApp}; one start/restore cycle per instance.
 */
public final class StdStreamCapture {

    /** Default buffer size (the last bytes are kept). */
    public static final int DEFAULT_MAX_BYTES = 64 * 1024;
    /** First line of the replay when output was dropped. */
    public static final String TRUNCATED_MARKER = "[output written while the TUI was up, truncated]\n";

    private final int maxBytes;
    private PrintStream origOut;
    private PrintStream origErr;
    private BoundedBuffer stray;

    public StdStreamCapture() {
        this(DEFAULT_MAX_BYTES);
    }

    /** @param maxBytes buffer bound; beyond it the oldest output is dropped */
    public StdStreamCapture(int maxBytes) {
        this.maxBytes = maxBytes;
    }

    /** Redirects {@code System.out} and {@code System.err} into the buffer. */
    public void start() {
        origOut = System.out;
        origErr = System.err;
        stray = new BoundedBuffer(maxBytes);
        PrintStream ps = new PrintStream(stray, true, StandardCharsets.UTF_8);
        System.setOut(ps);
        System.setErr(ps);
    }

    /** Puts the original streams back and replays the buffer to stderr. No-op if not started (idempotent). */
    public void restore() {
        if (origOut == null) return;
        System.setOut(origOut);
        System.setErr(origErr);
        byte[] b = stray.toByteArray();
        if (b.length > 0) {
            origErr.write(b, 0, b.length);
            origErr.flush();
        }
        origOut = null;
        origErr = null;
    }

    /** Keeps the last {@code max} bytes written. */
    private static final class BoundedBuffer extends OutputStream {
        private final int max;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private boolean truncated;

        BoundedBuffer(int max) {
            this.max = max;
        }

        @Override
        public synchronized void write(int b) {
            buf.write(b);
            trim();
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            buf.write(b, off, len);
            trim();
        }

        private void trim() {
            if (buf.size() <= max) return;
            byte[] all = buf.toByteArray();
            buf.reset();
            buf.write(all, all.length - max / 2, max / 2);
            truncated = true;
        }

        synchronized byte[] toByteArray() {
            byte[] b = buf.toByteArray();
            if (!truncated) return b;
            byte[] head = TRUNCATED_MARKER.getBytes(StandardCharsets.UTF_8);
            byte[] out = new byte[head.length + b.length];
            System.arraycopy(head, 0, out, 0, head.length);
            System.arraycopy(b, 0, out, head.length, b.length);
            return out;
        }
    }
}
