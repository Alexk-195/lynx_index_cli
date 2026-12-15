// @file_purpose Time-throttled console progress printer and progress-text formatter for refresh runs
// @keywords progress throttle stage tick advance step report describeProgress ProgressListener console

package lynxindex.refresh;

import lynxindex.ConsoleOutput;

/**
 * Time-throttled progress printer.
 *
 * <p>A {@link #stage} line marks a phase of the run and always prints; a {@link #tick} is a
 * within-phase update and prints only when the last line is old enough. A refresh over a large
 * corpus should say what it is doing without turning into one line per file — and a small one
 * should stay as quiet as it always was, which is why ticks are timed rather than counted.
 */
public final class RefreshProgress {
    private static final long INTERVAL_MS = 2_000;
    /** Shorter window while waiting on Meilisearch: there, an advance is the only news. */
    private static final long ADVANCE_INTERVAL_MS = 1_000;

    private final ConsoleOutput console;
    private final ProgressListener listener;
    private long lastPrint = System.currentTimeMillis();
    private int lastAdvance = 0;
    private boolean advanceReported = false;

    public RefreshProgress(ConsoleOutput console, ProgressListener listener) {
        this.console = console;
        this.listener = listener;
    }

    /**
     * Human-readable progress line: "reconciling 42% (1234/2900 files)", or
     * "scanning (12000 files)" while the total is unknown, or just the phase without counts.
     */
    public static String describeProgress(String phase, long done, long total, String unit) {
        if (total > 0) {
            long pct = Math.min(100, done * 100 / total);
            return String.format("%s %d%% (%d/%d %s)", phase, pct, done, total, unit);
        }
        if (total == 0) return phase + " 100%";
        return done >= 0 ? String.format("%s (%d %s)", phase, done, unit) : phase;
    }

    /** Structured progress for the listener (if any); never prints. */
    public void report(String phase, long done, long total, String unit) {
        if (listener != null) listener.update(phase, done, total, unit);
    }

    /**
     * Reports monotonic progress towards {@code total}: printed only when {@code done} has
     * actually moved since the last line, so the output tracks work completing rather than a
     * timer ticking. Still rate-limited, except for the line that reaches {@code total} —
     * which is suppressed too when nothing was reported before it, so a run whose queue
     * drains immediately stays quiet.
     */
    public void advance(int done, int total, String message) {
        if (done <= lastAdvance) return;
        long now = System.currentTimeMillis();
        boolean finishing = (done == total && advanceReported);
        if (!finishing && now - lastPrint < ADVANCE_INTERVAL_MS) return;
        lastAdvance = done;
        lastPrint = now;
        advanceReported = true;
        console.println("      " + message);
    }

    public void stage(String message) {
        console.printInfo(message);
        lastPrint = System.currentTimeMillis();
    }

    /** Sub-step of the current stage: always printed, indented under it. */
    public void step(String message) {
        console.println("      " + message);
        lastPrint = System.currentTimeMillis();
    }

    public void tick(String message) {
        long now = System.currentTimeMillis();
        if (now - lastPrint < INTERVAL_MS) return;
        lastPrint = now;
        console.println("      " + message);
    }
}
