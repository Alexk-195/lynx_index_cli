// @file_purpose Two-lane request scheduler: concurrent read lane (MCP before PROMPT) and single-worker exclusive lane (FIFO, PROMPT before AUTO), with request state machine, queue positions and shutdown; types, events and history queries in parent SchedulerBase
// @keywords RequestScheduler SchedulerBase submit setOriginLimit activeCount queuePosition queued remove cancel finish workerLoop liveWorkers shutdown isShutdown awaitTermination close ShutdownMode DRAIN CANCEL BUSY_MESSAGE RequestRejectedException noteCancelled read lane exclusive lane priority origin limit
package lynxindex;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.logging.Level;

/**
 * One scheduler for everything that executes commands (ticket 1972, epic #1970): prompt input,
 * MCP tool calls and auto-refresh.
 *
 * <p><b>Lanes.</b> Each request runs in the lane of its command ({@link CommandLane}, from
 * {@code CommandRegistry.laneOf}); the origin never changes the lane, it only sets the priority
 * inside the lane.
 * <ul>
 *   <li>{@link CommandLane#READ}: a bounded pool of {@code readThreads} workers; requests run
 *       concurrently.</li>
 *   <li>{@link CommandLane#EXCLUSIVE}: one worker; requests run strictly one at a time.</li>
 * </ul>
 * The lanes are independent: a read never waits behind an exclusive job here (the DB-level
 * reader-priority gate is #1975).
 *
 * <p><b>Priority.</b> Within a lane a queued request is dequeued by origin rank
 * {@code MCP < PROMPT < AUTO}, then in submit order (FIFO). So reads serve MCP before PROMPT, and
 * the exclusive lane runs PROMPT ahead of AUTO (MCP tools are all read lane since #1984). A
 * running request is never preempted.
 *
 * <p><b>Bounds.</b> Each lane holds at most {@code maxQueued*} QUEUED requests (running ones do
 * not count), and an origin can be capped on its QUEUED + RUNNING requests
 * ({@link #setOriginLimit}; the HTTP MCP server caps MCP at {@code mcp_http_max_pending_requests}).
 * A submit beyond either bound throws {@link RequestRejectedException} with the MCP
 * load-shedding text {@value #BUSY_MESSAGE}. Finished requests are kept in a bounded history.
 *
 * <p><b>Listeners</b> receive every state change on a dedicated event thread, in the order the
 * changes happened, so a slow listener never blocks a worker.
 *
 * <p>Pure Java: no TUI or DB dependency. The work of a request is a {@link Work} callback.
 *
 * <p>The vocabulary types ({@link Request}, {@link Origin}, {@link State}, ...), the shared lock
 * and state, event dispatch and the read-only queries ({@code find}, {@code running},
 * {@code history}) live in the parent {@link SchedulerBase} (ticket 2100).
 */
public final class RequestScheduler extends SchedulerBase implements AutoCloseable {

    /** Message of a rejected (queue full) submit; same text as the MCP HTTP 503 body. */
    public static final String BUSY_MESSAGE = "server busy, retry later";

    private static final Comparator<Request> PRIORITY =
        Comparator.<Request>comparingInt(r -> r.origin.ordinal()).thenComparingLong(r -> r.seq);

    private final Condition readAvailable = lock.newCondition();
    private final Condition exclusiveAvailable = lock.newCondition();
    private final TreeSet<Request> readQueue = new TreeSet<>(PRIORITY);
    private final TreeSet<Request> exclusiveQueue = new TreeSet<>(PRIORITY);
    private final List<Thread> workers = new ArrayList<>();
    private final AtomicLong nextId = new AtomicLong(1);

    /** Per-origin cap on QUEUED + RUNNING requests (#1982); absent = unlimited. */
    private final Map<Origin, Integer> originLimits = new HashMap<>();

    private ShutdownMode shutdownMode;
    private int liveWorkers;

    public RequestScheduler() {
        this(Options.DEFAULT);
    }

    public RequestScheduler(Options options) {
        super(options);
        for (int i = 0; i < options.readThreads(); i++) {
            workers.add(newThread("read-" + (i + 1), () -> workerLoop(CommandLane.READ)));
        }
        workers.add(newThread("exclusive", () -> workerLoop(CommandLane.EXCLUSIVE)));
        liveWorkers = workers.size();
        workers.forEach(Thread::start);
        eventThread.start();
    }

    /** Worker threads not yet exited; read by the event thread's exit check under {@link #lock}. */
    @Override
    protected int liveWorkers() {
        return liveWorkers;
    }

    // =========================================================================
    // Submit / queue queries / remove
    // =========================================================================

    /**
     * Queues a request in {@code lane}.
     *
     * @throws RequestRejectedException when the lane queue is full or the scheduler is shut down
     */
    public Request submit(Origin origin, String commandLine, CommandLane lane,
                          CapturedOutput output, Work work) {
        if (origin == null || lane == null || work == null) {
            throw new IllegalArgumentException("origin, lane and work are required");
        }
        lock.lock();
        try {
            if (shutdown) {
                throw new RequestRejectedException("scheduler is shut down");
            }
            Integer originLimit = originLimits.get(origin);
            if (originLimit != null) {
                int inFlight = countActive(origin);
                if (inFlight >= originLimit) {
                    throw new RequestRejectedException(BUSY_MESSAGE + " (" + origin.name().toLowerCase()
                        + " limit reached: " + inFlight + " requests queued or running)");
                }
            }
            TreeSet<Request> queue = queueOf(lane);
            int limit = lane == CommandLane.READ ? options.maxQueuedReads() : options.maxQueuedExclusive();
            if (queue.size() >= limit) {
                throw new RequestRejectedException(BUSY_MESSAGE + " (" + lane.name().toLowerCase()
                    + " lane queue full: " + queue.size() + " requests queued)");
            }
            Request r = new Request(nextId.getAndIncrement(), origin, commandLine, lane, output, work);
            queue.add(r);
            active.put(r.id, r);
            emit(r, null, State.QUEUED);
            (lane == CommandLane.READ ? readAvailable : exclusiveAvailable).signal();
            return r;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Caps the number of QUEUED + RUNNING requests of {@code origin} (#1982: the MCP HTTP
     * load-shedding limit {@code mcp_http_max_pending_requests}). A submit beyond it throws
     * {@link RequestRejectedException} with {@value #BUSY_MESSAGE}, like a full lane queue.
     *
     * @param limit maximum in-flight requests; {@code <= 0} removes the cap (unlimited)
     */
    public void setOriginLimit(Origin origin, int limit) {
        lock.lock();
        try {
            if (limit <= 0) originLimits.remove(origin); else originLimits.put(origin, limit);
        } finally {
            lock.unlock();
        }
    }

    /** Number of QUEUED + RUNNING requests of {@code origin}. */
    public int activeCount(Origin origin) {
        lock.lock();
        try {
            return countActive(origin);
        } finally {
            lock.unlock();
        }
    }

    /** Number of requests of {@code origin} in {@code state} (QUEUED or RUNNING; for /health and status). */
    public int countInState(Origin origin, State state) {
        lock.lock();
        try {
            int n = 0;
            for (Request r : active.values()) {
                if (r.origin == origin && r.state == state) n++;
            }
            return n;
        } finally {
            lock.unlock();
        }
    }

    private int countActive(Origin origin) {
        int n = 0;
        for (Request r : active.values()) {
            if (r.origin == origin) n++;
        }
        return n;
    }

    /**
     * Position of a request: 1-based place in its lane's dispatch order while QUEUED (1 = next),
     * 0 while RUNNING, -1 when finished or unknown.
     */
    public int queuePosition(long id) {
        lock.lock();
        try {
            Request r = active.get(id);
            if (r == null) return -1;
            if (r.state == State.RUNNING) return 0;
            int pos = 1;
            for (Request q : queueOf(r.lane)) {
                if (q == r) return pos;
                pos++;
            }
            return -1;
        } finally {
            lock.unlock();
        }
    }

    /** Removes a QUEUED request (it becomes CANCELLED). False when it is running, finished or unknown. */
    public boolean remove(long id) {
        lock.lock();
        try {
            Request r = active.get(id);
            if (r == null || r.state != State.QUEUED) return false;
            queueOf(r.lane).remove(r);
            r.cancelToken.cancel();
            noteCancelled(r, "removed from the queue before it started");
            finish(r, State.CANCELLED, null);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Cancels a request: a QUEUED one is removed (CANCELLED, with a short output line); a RUNNING
     * one is only flagged via its {@link CancelToken} ({@link Request#isCancelRequested()}), never
     * interrupted. A cancellable command stops at its next chunk boundary and ends CANCELLED; an
     * uncancellable one runs to its end (#1973). False when finished or unknown.
     */
    public boolean cancel(long id) {
        lock.lock();
        try {
            Request r = active.get(id);
            if (r == null) return false;
            if (r.state == State.QUEUED) return remove(id);
            r.cancelToken.cancel();
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** QUEUED requests of a lane in dispatch order. */
    public List<Request> queued(CommandLane lane) {
        lock.lock();
        try {
            return List.copyOf(queueOf(lane));
        } finally {
            lock.unlock();
        }
    }

    // =========================================================================
    // Shutdown
    // =========================================================================

    /** Stops accepting requests. Idempotent; a later CANCEL upgrades an earlier DRAIN. */
    public void shutdown(ShutdownMode mode) {
        lock.lock();
        try {
            if (shutdown && (shutdownMode == ShutdownMode.CANCEL || mode == ShutdownMode.DRAIN)) {
                return;
            }
            shutdown = true;
            shutdownMode = mode;
            if (mode == ShutdownMode.CANCEL) {
                for (TreeSet<Request> q : List.of(readQueue, exclusiveQueue)) {
                    for (Request r : new ArrayList<>(q)) {
                        q.remove(r);
                        r.cancelToken.cancel();
                        noteCancelled(r, "scheduler shut down before it started");
                        finish(r, State.CANCELLED, null);
                    }
                }
                for (Request r : active.values()) {
                    r.cancelToken.cancel();
                }
            }
            readAvailable.signalAll();
            exclusiveAvailable.signalAll();
            eventAvailable.signalAll();
        } finally {
            lock.unlock();
        }
    }

    /** True after {@link #shutdown}. */
    public boolean isShutdown() {
        lock.lock();
        try {
            return shutdown;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Waits until every worker and the event thread have exited (all events delivered).
     * Call {@link #shutdown} first. True when everything stopped within the timeout.
     */
    public boolean awaitTermination(long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        List<Thread> all = new ArrayList<>(workers);
        all.add(eventThread);
        for (Thread t : all) {
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (left <= 0) return !anyAlive(all);
            t.join(left);
        }
        return !anyAlive(all);
    }

    private static boolean anyAlive(List<Thread> threads) {
        for (Thread t : threads) if (t.isAlive()) return true;
        return false;
    }

    /** {@code shutdown(CANCEL)} and wait up to 30 s for running requests to end. */
    @Override
    public void close() {
        shutdown(ShutdownMode.CANCEL);
        try {
            if (!awaitTermination(30_000)) {
                LOG.warning("request scheduler: threads still running after 30 s");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // =========================================================================
    // Internals (all helpers below run with lock held unless noted)
    // =========================================================================

    private TreeSet<Request> queueOf(CommandLane lane) {
        return lane == CommandLane.READ ? readQueue : exclusiveQueue;
    }

    /**
     * Writes the short "Cancelled: ..." line into the request's captured output (if any). Used
     * when no command printed one (queued removal, shutdown, work that threw a bare
     * cancellation). Safe under {@link #lock}: the sink never calls back into the scheduler.
     */
    private static void noteCancelled(Request r, String why) {
        if (r.output == null) return;
        String cmd = r.commandLine == null ? "" : r.commandLine.trim().split("\\s+", 2)[0];
        r.output.stream().println("Cancelled: " + (cmd.isEmpty() ? "request" : cmd) + " - " + why);
        r.output.flushPartial();
    }

    private void finish(Request r, State to, Throwable error) {
        State from = r.state;
        r.error = error;
        r.finishedAt = Instant.now();
        r.state = to;
        active.remove(r.id);
        history.addLast(r);
        while (history.size() > options.historySize()) history.removeFirst();
        emit(r, from, to);
        r.finished.countDown();
    }

    /** Worker body (no lock held while running the work). */
    private void workerLoop(CommandLane lane) {
        TreeSet<Request> queue = queueOf(lane);
        Condition available = lane == CommandLane.READ ? readAvailable : exclusiveAvailable;
        try {
            while (true) {
                Request r;
                lock.lock();
                try {
                    while (queue.isEmpty() && !shutdown) {
                        available.awaitUninterruptibly();
                    }
                    if (queue.isEmpty()) return; // shut down and drained
                    r = queue.pollFirst();
                    r.startedAt = Instant.now();
                    r.state = State.RUNNING;
                    emit(r, State.QUEUED, State.RUNNING);
                } finally {
                    lock.unlock();
                }
                run(r);
            }
        } finally {
            lock.lock();
            try {
                liveWorkers--;
                eventAvailable.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    private void run(Request r) {
        State outcome;
        Throwable error = null;
        try (CancelToken.Scope ignored = CancelToken.bind(r.cancelToken)) {
            r.work.run(r);
            outcome = State.DONE;
        } catch (CancellationException | InterruptedException e) {
            outcome = State.CANCELLED;
            if (e instanceof InterruptedException) Thread.interrupted();
            if (!(e instanceof CancelledException ce && ce.isReported())) {
                noteCancelled(r, e.getMessage() == null ? "stopped" : e.getMessage());
            }
        } catch (Throwable t) {
            error = t;
            outcome = r.isCancelRequested() ? State.CANCELLED : State.FAILED;
            if (outcome == State.FAILED) {
                LOG.log(Level.WARNING, "request " + r.id + " failed: " + r.commandLine, t);
            }
        }
        lock.lock();
        try {
            finish(r, outcome, error);
        } finally {
            lock.unlock();
        }
    }
}
