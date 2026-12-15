// @file_purpose Parent class of RequestScheduler: request vocabulary types (Origin, State, ShutdownMode, Work, Listener, RequestRejectedException, Options, Request), the shared lock and state, listener event dispatch on the event thread, and read-only queries
// @keywords SchedulerBase RequestScheduler Request Origin State QUEUED RUNNING DONE FAILED CANCELLED ShutdownMode DRAIN CANCEL Work Listener onStateChange RequestRejectedException Options historySize find running history addListener removeListener emit eventLoop event thread liveWorkers THREAD_PREFIX exitCode setExitCode cancelToken
package lynxindex;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Vocabulary, shared state, event dispatch and read-only queries of the request scheduler
 * (ticket 2100, moved out of {@link RequestScheduler} unchanged). {@link RequestScheduler} is the
 * only subclass; it owns the lane queues, the workers and the request state machine (submit,
 * cancel, remove, finish, shutdown).
 *
 * <p>The nested types are inherited, so {@code RequestScheduler.Request} etc. still compile;
 * single-type imports must use the canonical name ({@code import lynxindex.SchedulerBase.Request;}).
 *
 * <p>All shared state is guarded by {@link #lock}; the subclass holds it while it changes a
 * request and calls {@link #emit} under it, so listeners see changes in the order they happened.
 */
public abstract class SchedulerBase {

    protected static final Logger LOG = Log.get("request_scheduler");

    /** Thread name prefix of every scheduler thread (workers and event dispatcher). */
    public static final String THREAD_PREFIX = "request-scheduler-";

    /** Where a request came from. Declaration order is the priority order (first = highest). */
    public enum Origin { MCP, PROMPT, AUTO }

    /** Request lifecycle: QUEUED -> RUNNING -> DONE|FAILED|CANCELLED, or QUEUED -> CANCELLED. */
    public enum State {
        QUEUED, RUNNING, DONE, FAILED, CANCELLED;

        /** True for DONE, FAILED and CANCELLED. */
        public boolean isFinished() {
            return this == DONE || this == FAILED || this == CANCELLED;
        }
    }

    /** How {@link RequestScheduler#shutdown(ShutdownMode)} treats queued requests. */
    public enum ShutdownMode {
        /** Stop accepting, run every queued request, then stop. */
        DRAIN,
        /** Stop accepting, cancel queued requests, ask running ones to cancel, then stop. */
        CANCEL
    }

    /** The work of a request. Throwing {@link CancellationException} or {@link InterruptedException} means CANCELLED. */
    @FunctionalInterface
    public interface Work {
        void run(Request request) throws Exception;
    }

    /** Receives request state changes on the scheduler's event thread. */
    @FunctionalInterface
    public interface Listener {
        /**
         * @param request the request (its getters reflect the current, possibly later, state)
         * @param from    previous state, {@code null} for the initial QUEUED event
         * @param to      new state
         */
        void onStateChange(Request request, State from, State to);
    }

    /** Thrown by {@link RequestScheduler#submit} when a lane queue is full or the scheduler is shut down. */
    public static final class RequestRejectedException extends RuntimeException {
        public RequestRejectedException(String message) {
            super(message);
        }
    }

    /** Sizing; all values must be positive. */
    public record Options(int readThreads, int maxQueuedReads, int maxQueuedExclusive, int historySize) {
        public static final Options DEFAULT = new Options(4, 64, 32, 200);

        public Options {
            if (readThreads < 1 || maxQueuedReads < 1 || maxQueuedExclusive < 1 || historySize < 1) {
                throw new IllegalArgumentException("RequestScheduler options must be positive");
            }
        }
    }

    /**
     * One submitted command execution. Thread-safe; state is changed only by the scheduler
     * ({@link RequestScheduler} writes the package-private fields under the scheduler lock).
     */
    public static final class Request {
        final long id;
        final long seq;
        final Origin origin;
        final String commandLine;
        final CommandLane lane;
        final CapturedOutput output;
        final Work work;
        private final Instant submittedAt;
        final CountDownLatch finished = new CountDownLatch(1);

        volatile State state = State.QUEUED;
        volatile Instant startedAt;
        volatile Instant finishedAt;
        volatile Throwable error;
        private volatile int exitCode;
        final CancelToken cancelToken = new CancelToken();

        Request(long id, Origin origin, String commandLine, CommandLane lane,
                CapturedOutput output, Work work) {
            this.id = id;
            this.seq = id;
            this.origin = origin;
            this.commandLine = commandLine;
            this.lane = lane;
            this.output = output;
            this.work = work;
            this.submittedAt = Instant.now();
        }

        public long id() { return id; }
        public Origin origin() { return origin; }
        public String commandLine() { return commandLine; }
        public CommandLane lane() { return lane; }
        public State state() { return state; }
        public Instant submittedAt() { return submittedAt; }
        /** Null until RUNNING (stays null for a request cancelled while queued). */
        public Instant startedAt() { return startedAt; }
        /** Null until finished. */
        public Instant finishedAt() { return finishedAt; }
        /** The failure of a FAILED (or cancelled-by-exception) request, else null. */
        public Throwable error() { return error; }
        /** Captured output of the command, or null when the submitter did not capture it. */
        public CapturedOutput output() { return output; }
        /** True once cancellation was asked for; long work polls it at safe points (#1973). */
        public boolean isCancelRequested() { return cancelToken.isCancelled(); }
        /**
         * The request's cancel token (#1973). It is bound to the worker thread while the work runs,
         * so commands reach it via {@link CancelToken#current()}.
         */
        public CancelToken cancelToken() { return cancelToken; }
        /**
         * Exit code the work reported (#1974; 0 = success, as {@code LynxIndexCLI.getExitCode()}).
         * Set by the work before it returns, so it is final once the request is finished.
         */
        public int exitCode() { return exitCode; }
        /** Records the exit code of the work; called by the work itself. */
        public void setExitCode(int code) { this.exitCode = code; }

        /** Blocks until the request is finished. */
        public void await() throws InterruptedException {
            finished.await();
        }

        /** Blocks up to {@code timeoutMs}; true when the request finished. */
        public boolean await(long timeoutMs) throws InterruptedException {
            return finished.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        @Override
        public String toString() {
            return "Request#" + id + "[" + origin + " " + lane + " " + state + " '" + commandLine + "']";
        }
    }

    private record Event(Request request, State from, State to) {}

    protected final Options options;
    /** The one scheduler lock; guards every field below and the subclass's queues and counters. */
    protected final ReentrantLock lock = new ReentrantLock();
    protected final Condition eventAvailable = lock.newCondition();
    /** QUEUED + RUNNING requests by id. */
    protected final Map<Long, Request> active = new HashMap<>();
    /** Finished requests, oldest first, bounded by {@link Options#historySize()}. */
    protected final Deque<Request> history = new ArrayDeque<>();
    private final Deque<Event> events = new ArrayDeque<>();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    /** The event dispatcher thread; created here, started by the subclass after its workers. */
    protected final Thread eventThread;

    protected boolean shutdown;

    protected SchedulerBase(Options options) {
        this.options = options;
        this.eventThread = newThread("events", this::eventLoop);
    }

    protected static Thread newThread(String name, Runnable body) {
        Thread t = new Thread(body, THREAD_PREFIX + name);
        t.setDaemon(true);
        return t;
    }

    public Options options() {
        return options;
    }

    /**
     * Number of worker threads that have not exited yet. Called by the event thread with
     * {@link #lock} held: it exits once {@code shutdown && liveWorkers() == 0} and no event is
     * left. The subclass must signal {@link #eventAvailable} under the lock when it drops.
     */
    protected abstract int liveWorkers();

    // =========================================================================
    // Queries
    // =========================================================================

    /** A queued, running or still-in-history request by id. */
    public Optional<Request> find(long id) {
        lock.lock();
        try {
            Request r = active.get(id);
            if (r != null) return Optional.of(r);
            for (Request h : history) {
                if (h.id == id) return Optional.of(h);
            }
            return Optional.empty();
        } finally {
            lock.unlock();
        }
    }

    /** RUNNING requests, ordered by id. */
    public List<Request> running() {
        lock.lock();
        try {
            List<Request> out = new ArrayList<>();
            for (Request r : active.values()) {
                if (r.state == State.RUNNING) out.add(r);
            }
            out.sort(Comparator.comparingLong(Request::id));
            return out;
        } finally {
            lock.unlock();
        }
    }

    /** Finished requests, oldest first, at most {@link Options#historySize()}. */
    public List<Request> history() {
        lock.lock();
        try {
            return List.copyOf(history);
        } finally {
            lock.unlock();
        }
    }

    // =========================================================================
    // Listeners and event dispatch
    // =========================================================================

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** Queues a state change for the event thread. Call with {@link #lock} held. */
    protected final void emit(Request r, State from, State to) {
        events.addLast(new Event(r, from, to));
        eventAvailable.signal();
    }

    /** Delivers events in order; exits once shut down, all workers ended and the queue is empty. */
    private void eventLoop() {
        while (true) {
            Event e;
            lock.lock();
            try {
                while (events.isEmpty() && !(shutdown && liveWorkers() == 0)) {
                    eventAvailable.awaitUninterruptibly();
                }
                if (events.isEmpty()) return;
                e = events.pollFirst();
            } finally {
                lock.unlock();
            }
            for (Listener l : listeners) {
                try {
                    l.onStateChange(e.request, e.from, e.to);
                } catch (Throwable t) {
                    LOG.log(Level.WARNING, "request scheduler listener failed", t);
                }
            }
        }
    }
}
