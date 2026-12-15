// @file_purpose Background timer thread (ticket 1595) that submits due auto_refresh rows to the RequestScheduler as origin AUTO in the exclusive lane (ticket 1974)
// @keywords AutoRefreshScheduler tick listEnabled submitTask Origin.AUTO exclusive lane inFlight markQueued clearStaleProgress isDue next_run_at cron ZoneId markRun daemon requestRow
package lynxindex;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * One dedicated daemon thread that wakes every {@code tickIntervalMs} (60 s in production; the
 * first tick is also {@code tickIntervalMs} after {@link #start()}, so a one-shot
 * non-interactive CLI run never begins a refresh it can't finish) and, on each wake, checks
 * every enabled {@link AutoRefresh} row for whether {@code now >= next_run_at}. Due rows are submitted, in row-id order, as {@link AutoRefreshTask}s to
 * the {@link RequestScheduler} ({@link LynxIndexCLI#submitTask}) as origin
 * {@link RequestScheduler.Origin#AUTO AUTO} in the {@link CommandLane#EXCLUSIVE exclusive} lane
 * (ticket 1974): they queue behind prompt and MCP writes, run one at a time with every other
 * exclusive job, show up in the scheduler's queue/history and can be cancelled. This thread
 * itself does no refresh work and no DB writes beyond reading the schedule and marking
 * submitted rows {@code queued} (ticket #1590/#1595).
 *
 * <p>A request removed from the queue before it started (cancel, shutdown) never runs its task,
 * so a scheduler listener releases the row and clears its {@code queued} progress; the row is
 * then due again on the next tick.
 *
 * <p>Clock and tick interval are injectable so tests never wait a real 60 s.
 */
public class AutoRefreshScheduler {

    private static final Logger LOG = Log.get("auto_refresh_scheduler");

    /** Production tick period / initial delay, in milliseconds. */
    public static final long DEFAULT_TICK_INTERVAL_MS = 60_000L;

    private final LynxIndexCLI cli;
    private final long tickIntervalMs;
    private final LongSupplier nowSecondsSupplier;
    private final ZoneId zone;
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    /** Request id -> schedule row id of the requests this scheduler submitted. */
    private final Map<Long, Long> requestRow = new ConcurrentHashMap<>();
    private RequestScheduler listenedTo;

    private Thread thread;
    private volatile boolean running = false;

    public AutoRefreshScheduler(LynxIndexCLI cli) {
        this(cli, DEFAULT_TICK_INTERVAL_MS, () -> System.currentTimeMillis() / 1000L);
    }

    public AutoRefreshScheduler(LynxIndexCLI cli, long tickIntervalMs, LongSupplier nowSecondsSupplier) {
        this(cli, tickIntervalMs, nowSecondsSupplier, ZoneId.systemDefault());
    }

    public AutoRefreshScheduler(LynxIndexCLI cli, long tickIntervalMs, LongSupplier nowSecondsSupplier, ZoneId zone) {
        this.zone = zone;
        this.cli = cli;
        this.tickIntervalMs = tickIntervalMs;
        this.nowSecondsSupplier = nowSecondsSupplier;
    }

    /** The clock this scheduler ticks against; also usable by callers (e.g. {@code status}) that
     *  want to report against the same "now" the scheduler uses. */
    public LongSupplier getClock() {
        return nowSecondsSupplier;
    }

    /** Starts the daemon thread. No-op if already started. */
    public synchronized void start() {
        if (thread != null) return;
        clearStaleProgress();
        running = true;
        thread = new Thread(this::loop, "auto-refresh-scheduler");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Drops progress left behind by a run whose process died mid-refresh: nothing can be in
     * flight before this scheduler's first tick, so any stored progress is stale.
     */
    private void clearStaleProgress() {
        Database.acquireGate();
        try {
            new AutoRefresh(Database.getConnection()).clearAllProgress();
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "failed to clear stale progress: " + e.getMessage(), e);
        } finally {
            Database.releaseGate();
        }
    }

    /** Marks a just-submitted row as waiting for the runner, so list/verify show it is pending. */
    private void markQueued(long rowId, long now) {
        Database.acquireGate();
        try {
            new AutoRefresh(Database.getConnection()).setProgress(rowId, "queued", now);
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "failed to mark row " + rowId + " queued: " + e.getMessage(), e);
        } finally {
            Database.releaseGate();
        }
    }

    /** Returns true once {@link #start()} has been called (and {@link #close()} hasn't cleared it). */
    public synchronized boolean isRunning() {
        return thread != null;
    }

    private void loop() {
        while (running) {
            try {
                Thread.sleep(tickIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (!running) break;
            try {
                tick();
            } catch (Throwable t) {
                LOG.log(Level.SEVERE, "tick failed: " + t.getMessage(), t);
            }
        }
    }

    /**
     * Runs one tick synchronously: lists enabled rows and submits every due one whose id is not
     * already in flight, in row-id order. Public so tests can drive the submission logic
     * directly, without waiting for a real sleep or relying on the background thread's timing.
     *
     * @return the ids of the rows actually submitted this call (empty if none were due, or all
     *         due rows were already in flight) — lets tests assert a row is not resubmitted.
     */
    public List<Long> tick() {
        long now = nowSecondsSupplier.getAsLong();
        List<Long> submitted = new ArrayList<>();
        List<AutoRefresh.Entry> rows;
        Database.acquireRead();
        try {
            rows = new AutoRefresh(Database.getConnection()).listEnabled();
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "failed to list auto_refresh rows: " + e.getMessage(), e);
            return submitted;
        } finally {
            Database.releaseRead();
        }
        for (AutoRefresh.Entry row : rows) {
            if (!isDue(row, now)) continue;
            if (!inFlight.add(row.id())) continue; // already queued/running: don't pile up duplicates
            markQueued(row.id(), now);
            AutoRefreshTask task = new AutoRefreshTask(this, row, now);
            try {
                RequestScheduler requests = cli.getRequestScheduler();
                listenTo(requests);
                RequestScheduler.Request r = cli.submitTask(RequestScheduler.Origin.AUTO,
                    task.getName(), CommandLane.EXCLUSIVE, req -> task.run(cli, CHECKPOINT));
                requestRow.put(r.id(), row.id());
                if (r.state().isFinished() && requestRow.remove(r.id()) != null && r.startedAt() == null) {
                    // removed before the listener could see it recorded (e.g. concurrent shutdown)
                    inFlight.remove(row.id());
                    clearProgress(row.id());
                }
            } catch (RequestScheduler.RequestRejectedException e) {
                LOG.warning("auto-refresh row " + row.id() + " not submitted: " + e.getMessage());
                inFlight.remove(row.id());
                clearProgress(row.id());
                continue;
            }
            submitted.add(row.id());
        }
        return submitted;
    }

    /**
     * Checkpoint passed to the task between its units: stops it at the next chunk boundary once
     * its request is cancelled (the request's token is bound on the worker thread; under a
     * shield it is {@link CancelToken#NONE} and never stops).
     */
    private static final Runnable CHECKPOINT =
        () -> CancelToken.current().throwIfCancelled("auto-refresh stopped between two units");

    /** Registers (once per scheduler) the listener that releases rows whose request never ran. */
    private synchronized void listenTo(RequestScheduler requests) {
        if (listenedTo == requests) return;
        listenedTo = requests;
        requests.addListener((r, from, to) -> {
            if (!to.isFinished()) return;
            Long rowId = requestRow.remove(r.id());
            if (rowId == null || r.startedAt() != null) return; // a started task releases itself
            inFlight.remove(rowId);
            clearProgress(rowId);
        });
    }

    /** Drops the {@code queued} marker of a row whose request was removed before it ran. */
    private void clearProgress(long rowId) {
        if (!Database.isInitialized()) return;
        Database.acquireWrite();
        try {
            new AutoRefresh(Database.getConnection()).setProgress(rowId, null, 0L);
        } catch (SQLException | RuntimeException e) {
            LOG.log(Level.WARNING, "failed to clear progress of row " + rowId + ": " + e.getMessage(), e);
        } finally {
            Database.releaseWrite();
        }
    }

    /** {@code now >= next_run_at}. Public for direct unit testing. */
    public static boolean isDue(AutoRefresh.Entry row, long now) {
        return now >= row.nextRunAt();
    }

    /** Time zone cron rows are evaluated in (JVM default unless injected). */
    public ZoneId getZone() {
        return zone;
    }

    /** Called by {@link AutoRefreshTask} when it finishes (success or failure) so the row can be resubmitted next tick. */
    void release(long rowId) {
        inFlight.remove(rowId);
    }

    /** Exposed for tests asserting a row is not resubmitted while a task for it is queued/running. */
    public boolean isInFlight(long rowId) {
        return inFlight.contains(rowId);
    }

    /** Stops the thread cleanly, mirroring {@link BackgroundTaskRunner#close()}'s interrupt+join(timeout) pattern. */
    public synchronized void close() {
        running = false;
        Thread toJoin = thread;
        thread = null;
        if (toJoin == null) return;
        toJoin.interrupt();
        try {
            toJoin.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
