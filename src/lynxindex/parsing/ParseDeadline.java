// @file_purpose ParseDeadline: wall-clock deadline of one file's parse plus extraction, checked by the native progress callback and the extractor loops.
// @keywords ParseDeadline ParseTimeoutException afterMillis ofNanos expiringAfterChecks expiringAfterPolls budgetMillis pollNative wall-clock deadline
package lynxindex.parsing;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Time budget of one file's element parsing (ticket 2453). One instance covers the native parse and the Java
 * extraction walk; the native side polls {@link #expired()} from the Tree-sitter progress callback, the extractors
 * call {@link #check()} once per loop iteration. Pure value object: no DB, no logging. Thread-safe.
 *
 * <p>{@link #NONE} never expires (the behaviour of {@code extract(...)} without a deadline).
 */
public class ParseDeadline {
    /** A deadline that never expires. */
    public static final ParseDeadline NONE = new ParseDeadline(0) {
        @Override public boolean expired() { return false; }
    };

    private final long budgetMs;
    private final long startNanos = System.nanoTime();
    private final long budgetNanos;

    private ParseDeadline(long budgetMs) {
        this(budgetMs, budgetMs * 1_000_000L);
    }

    private ParseDeadline(long budgetMs, long budgetNanos) {
        this.budgetMs = budgetMs;
        this.budgetNanos = budgetNanos;
    }

    /** A deadline {@code ms} milliseconds from now; {@code ms <= 0} means no deadline ({@link #NONE}). */
    public static ParseDeadline afterMillis(long ms) {
        return ms <= 0 ? NONE : new ParseDeadline(ms);
    }

    /**
     * Test seam: a deadline of {@code budgetNanos} nanoseconds (0 = expired immediately) that reports
     * {@code reportedMs} in its timeout message.
     */
    public static ParseDeadline ofNanos(long budgetNanos, long reportedMs) {
        return new ParseDeadline(reportedMs, Math.max(0, budgetNanos));
    }

    /**
     * Test seam, deterministic: {@link #check()} (the extractor checkpoints and the check before the native parse)
     * passes {@code n} times and fails from then on, whatever the clock says. The native progress callback never
     * cancels.
     */
    public static ParseDeadline expiringAfterChecks(int n, long reportedMs) {
        AtomicInteger calls = new AtomicInteger();
        return new ParseDeadline(reportedMs) {
            @Override public boolean expired() { return calls.incrementAndGet() > n; }
            @Override boolean pollNative() { return false; }
        };
    }

    /**
     * Test seam, deterministic: the native progress callback lets {@code n} polls pass and cancels the parse from
     * then on; {@link #check()} never fails (so the cancel provably comes from the native parse).
     */
    public static ParseDeadline expiringAfterPolls(int n, long reportedMs) {
        AtomicInteger calls = new AtomicInteger();
        return new ParseDeadline(reportedMs) {
            @Override public boolean expired() { return false; }
            @Override boolean pollNative() { return calls.incrementAndGet() > n; }
        };
    }

    /** What the native progress callback asks: cancel now? */
    boolean pollNative() {
        return expired();
    }

    /** True once the budget is used up. Cheap (one clock read). */
    public boolean expired() {
        return System.nanoTime() - startNanos >= budgetNanos;
    }

    /** The configured budget in milliseconds, as reported in the failure message. */
    public long budgetMillis() {
        return budgetMs;
    }

    /** Extractor checkpoint: throws {@link ParseTimeoutException} when the budget is used up. */
    public void check() {
        if (expired()) {
            throw new ParseTimeoutException(budgetMs);
        }
    }

    /** Raised when the parse or the extraction of one file exceeded its {@link ParseDeadline}. */
    public static final class ParseTimeoutException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final long millis;

        public ParseTimeoutException(long millis) {
            super("parse timed out after " + millis + " ms");
            this.millis = millis;
        }

        /** The budget that was exceeded, in milliseconds. */
        public long millis() {
            return millis;
        }
    }
}
