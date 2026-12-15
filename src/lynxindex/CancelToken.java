// @file_purpose Cooperative cancellation token of a running request, bound per thread; long commands poll it at chunk boundaries and stop cleanly
// @keywords CancelToken CancelledException cancel isCancelled throwIfCancelled bind shield Scope thread-local cooperative cancellation chunk boundary uncancellable
package lynxindex;

/**
 * Cooperative cancellation of one running request (ticket 1973, DESIGN.md §9b).
 *
 * <p>Every {@link RequestScheduler.Request} owns a token. While its work runs, the scheduler binds
 * the token to the worker thread ({@link #bind}), so code deep inside a command reaches it with
 * {@link #current()} without passing it through every signature. {@code RequestScheduler.cancel}
 * only sets the flag; it never interrupts the thread (an interrupt closes JDBC/NIO channels).
 * Long commands poll the token at their natural boundaries (after a write chunk, between files,
 * between Meilisearch polls) and stop with a {@link CancelledException}, leaving no half-written
 * state.
 *
 * <p>Code that must not be cut short runs under {@link #shield()}: inside it {@link #current()} is
 * {@link #NONE}, which never reports a cancel. The command registry shields every command that
 * does not declare itself cancellable, so cancellation is opt-in per command.
 *
 * <p>Thread-safe: the flag is volatile, the binding is thread-local.
 */
public final class CancelToken {

    /** A token that is never cancelled: the default binding and the binding inside {@link #shield()}. */
    public static final CancelToken NONE = new CancelToken(false);

    private static final ThreadLocal<CancelToken> CURRENT = ThreadLocal.withInitial(() -> NONE);

    private final boolean cancellable;
    private volatile boolean cancelled;

    /** A new, not yet cancelled token. */
    public CancelToken() {
        this(true);
    }

    private CancelToken(boolean cancellable) {
        this.cancellable = cancellable;
    }

    /** Asks the holder to stop at its next safe point. Idempotent; a no-op on {@link #NONE}. */
    public void cancel() {
        if (cancellable) cancelled = true;
    }

    /** True once {@link #cancel()} was called. */
    public boolean isCancelled() {
        return cancelled;
    }

    /** Throws {@link CancelledException} (message "cancelled") when cancelled. */
    public void throwIfCancelled() {
        if (cancelled) throw new CancelledException("cancelled");
    }

    /** Throws {@link CancelledException} with {@code message} when cancelled. */
    public void throwIfCancelled(String message) {
        if (cancelled) throw new CancelledException(message);
    }

    /** The token bound to the calling thread, {@link #NONE} when nothing is bound. */
    public static CancelToken current() {
        return CURRENT.get();
    }

    /** Shortcut for {@code current().throwIfCancelled()}. */
    public static void checkCurrent() {
        CURRENT.get().throwIfCancelled();
    }

    /**
     * Binds {@code token} to the calling thread until the returned scope is closed, which restores
     * the previous binding. Use with try-with-resources.
     */
    public static Scope bind(CancelToken token) {
        CancelToken prev = CURRENT.get();
        CURRENT.set(token == null ? NONE : token);
        return new Scope(prev);
    }

    /** Binds {@link #NONE} until the scope is closed: a section that must run to its end. */
    public static Scope shield() {
        return bind(NONE);
    }

    /** Restores the previous binding on {@link #close()}. */
    public static final class Scope implements AutoCloseable {
        private final CancelToken prev;
        private boolean closed;

        private Scope(CancelToken prev) {
            this.prev = prev;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            CURRENT.set(prev);
        }
    }
}
