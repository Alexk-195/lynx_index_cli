// @file_purpose Reader-priority read/write gate over the single shared SQLite connection (ticket 1975): readers share, a write chunk is exclusive, waiting readers always run before the next write chunk
// @keywords DbGate reader-priority readers-win acquireRead releaseRead acquireWrite releaseWrite write chunk writer starvation waitingReaders activeReaders upgrade downgrade GateStats snapshot
package lynxindex;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;

/**
 * The one gate every database access in the process goes through (DESIGN.md §9b, ticket 1975).
 *
 * <p><b>Rules.</b>
 * <ul>
 *   <li><b>Readers share.</b> Any number of threads hold the read side at once. With no write
 *       chunk active a reader is admitted immediately, even while writers are waiting.</li>
 *   <li><b>A write chunk is exclusive.</b> It starts only when no reader is running <i>or
 *       waiting</i> and no other write chunk is active.</li>
 *   <li><b>Readers win.</b> When a write chunk ends, every reader that queued during it is
 *       admitted before any writer can take the next chunk (waiting readers are counted under
 *       the gate's monitor, and a writer's admission condition includes {@code waitingReaders == 0}).
 *       A reader therefore waits for at most the one write chunk that was running when it
 *       arrived.</li>
 *   <li><b>Writer starvation is accepted, never hidden.</b> Under continuous read load a writer
 *       may wait indefinitely. It never preempts a reader. Once it has waited longer than
 *       {@link #setWriterWaitWarnMs} it logs one warning (and {@link #snapshot()} reports the wait),
 *       and when it finally gets in it still runs just one chunk before readers win again.</li>
 *   <li>Writers are admitted among themselves in arrival order (ticket numbers).</li>
 * </ul>
 *
 * <p><b>Reentrancy.</b> A reader may take the read side again; a writer may take the write
 * side again and may also take the read side (it already excludes everybody). Releasing the
 * write side while still holding nested reads downgrades the thread to a plain reader. A
 * thread holding only the read side that asks for the write side gets an
 * {@link IllegalStateException}: an upgrade would wait for itself to stop reading, i.e.
 * deadlock.
 *
 * <p>All waits are uninterruptible (like {@code ReentrantLock.lock()} before): an interrupt
 * received while waiting is kept and re-asserted once the gate is held, so the caller's next
 * checkpoint sees it.
 */
public final class DbGate {

    private static final Logger LOG = Log.get("db_gate");

    /** Point-in-time view of the gate, for diagnostics (Tasks view, status, logs). */
    public record GateStats(int activeReaders, int waitingReaders, boolean writerActive,
                            int waitingWriters, long oldestWriterWaitMs, long writeChunks,
                            long lastWriteHoldMs, long maxWriteHoldMs, long starvedWriters,
                            long maxReaderWaitChunks, long maxReaderWaitMs) {}

    /** Per-thread hold counts. */
    private static final class Holds {
        /** Read holds that count in {@link #activeReaders} (taken while not the writer). */
        int read;
        /** Read holds taken while this thread was the writer (not counted as readers). */
        int readUnderWrite;
        /** Reentrant write holds. */
        int write;
    }

    private final ReentrantLock monitor = new ReentrantLock();
    private final Condition changed = monitor.newCondition();
    private final ThreadLocal<Holds> holds = ThreadLocal.withInitial(Holds::new);

    private int activeReaders;
    private int waitingReaders;
    private Thread writer;
    private long writerSinceNanos;
    private long nextTicket;
    private long servingTicket;
    private int waitingWriters;
    /** Wait start of each waiting writer, in ticket (= admission) order. */
    private final ArrayDeque<Long> writerWaitStarts = new ArrayDeque<>();
    private long writeChunks;
    private long lastWriteHoldNanos;
    private long maxWriteHoldNanos;
    private long starvedWriters;
    /** Most write chunks any one reader had to wait for (the reader-priority guarantee: <= 1). */
    private long maxReaderWaitChunks;
    private long maxReaderWaitNanos;

    private volatile long writerWaitWarnNanos = TimeUnit.SECONDS.toNanos(5);
    private volatile long writeHoldWarnNanos = TimeUnit.SECONDS.toNanos(2);

    /** Warn (once per wait) when a writer has waited this long for readers; {@code <= 0} disables. */
    public void setWriterWaitWarnMs(long ms) {
        writerWaitWarnNanos = ms <= 0 ? 0 : TimeUnit.MILLISECONDS.toNanos(ms);
    }

    /** Warn when one write chunk held the gate this long (a missing chunk boundary); {@code <= 0} disables. */
    public void setWriteHoldWarnMs(long ms) {
        writeHoldWarnNanos = ms <= 0 ? 0 : TimeUnit.MILLISECONDS.toNanos(ms);
    }

    // =====================================================================
    // Read side
    // =====================================================================

    /** Blocks until this thread holds the read side. Pair with {@link #releaseRead()}. */
    public void acquireRead() {
        Holds h = holds.get();
        monitor.lock();
        try {
            Thread me = Thread.currentThread();
            if (writer == me) {
                h.readUnderWrite++;
                return;
            }
            if (h.read > 0) {
                // Reentrant read: never wait (a writer cannot be active while we read).
                h.read++;
                return;
            }
            boolean interrupted = false;
            long chunksAtArrival = writeChunks;
            long arrival = System.nanoTime();
            waitingReaders++;
            try {
                while (writer != null) {
                    try {
                        changed.await();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            } finally {
                waitingReaders--;
            }
            activeReaders++;
            h.read = 1;
            long waitedChunks = writeChunks - chunksAtArrival;
            if (waitedChunks > maxReaderWaitChunks) maxReaderWaitChunks = waitedChunks;
            long waitedNanos = System.nanoTime() - arrival;
            if (waitedNanos > maxReaderWaitNanos) maxReaderWaitNanos = waitedNanos;
            if (interrupted) me.interrupt();
        } finally {
            monitor.unlock();
        }
    }

    /** Releases one read hold taken by {@link #acquireRead()} on this thread. */
    public void releaseRead() {
        Holds h = holds.get();
        monitor.lock();
        try {
            if (h.readUnderWrite > 0) {
                h.readUnderWrite--;
                return;
            }
            if (h.read <= 0) throw new IllegalMonitorStateException("read side not held by this thread");
            if (--h.read == 0) {
                activeReaders--;
                if (activeReaders == 0) changed.signalAll();
            }
        } finally {
            monitor.unlock();
        }
    }

    // =====================================================================
    // Write side
    // =====================================================================

    /**
     * Blocks until this thread holds the write side: no other writer, no reader running and
     * none waiting, and every earlier writer served. Pair with {@link #releaseWrite()}.
     *
     * @throws IllegalStateException if this thread holds only the read side (upgrade)
     */
    public void acquireWrite() {
        Holds h = holds.get();
        monitor.lock();
        try {
            Thread me = Thread.currentThread();
            if (writer == me) {
                h.write++;
                return;
            }
            if (h.read > 0) {
                throw new IllegalStateException(
                    "DB gate: cannot take the write side while holding the read side (upgrade would deadlock)");
            }
            long ticket = nextTicket++;
            long start = System.nanoTime();
            writerWaitStarts.addLast(start);
            waitingWriters++;
            boolean interrupted = false;
            boolean warned = false;
            try {
                while (writer != null || activeReaders > 0 || waitingReaders > 0 || ticket != servingTicket) {
                    long warnAfter = writerWaitWarnNanos;
                    try {
                        if (warnAfter > 0 && !warned) {
                            long left = warnAfter - (System.nanoTime() - start);
                            if (left <= 0) {
                                warned = true;
                                starvedWriters++;
                                LOG.warning(String.format(
                                    "write chunk waiting %d ms for readers (active=%d waiting=%d) - readers have priority",
                                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                                    activeReaders, waitingReaders));
                            } else {
                                changed.awaitNanos(left);
                            }
                        } else {
                            changed.await();
                        }
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            } finally {
                waitingWriters--;
            }
            servingTicket++;
            writerWaitStarts.pollFirst();
            writer = me;
            writerSinceNanos = System.nanoTime();
            h.write = 1;
            if (interrupted) me.interrupt();
        } finally {
            monitor.unlock();
        }
    }

    /** Releases one write hold; the last one ends the write chunk and admits waiting readers first. */
    public void releaseWrite() {
        Holds h = holds.get();
        monitor.lock();
        try {
            if (writer != Thread.currentThread()) {
                throw new IllegalMonitorStateException("write side not held by this thread");
            }
            if (--h.write > 0) return;
            long held = System.nanoTime() - writerSinceNanos;
            writeChunks++;
            lastWriteHoldNanos = held;
            if (held > maxWriteHoldNanos) maxWriteHoldNanos = held;
            writer = null;
            if (h.readUnderWrite > 0) {
                // Downgrade: nested reads outlive the write chunk.
                h.read += h.readUnderWrite;
                h.readUnderWrite = 0;
                activeReaders++;
            }
            changed.signalAll();
            long warn = writeHoldWarnNanos;
            if (warn > 0 && held > warn) {
                LOG.warning(String.format("write chunk held the DB gate %d ms (readers waited) - missing chunk boundary?",
                    TimeUnit.NANOSECONDS.toMillis(held)));
            }
        } finally {
            monitor.unlock();
        }
    }

    // =====================================================================
    // Introspection
    // =====================================================================

    /** Resets the max-wait / max-hold counters (diagnostics, tests). */
    public void resetStats() {
        monitor.lock();
        try {
            maxReaderWaitChunks = 0;
            maxReaderWaitNanos = 0;
            maxWriteHoldNanos = 0;
            starvedWriters = 0;
        } finally {
            monitor.unlock();
        }
    }

    /** True if this thread holds the read or the write side. */
    public boolean isHeldByCurrentThread() {
        Holds h = holds.get();
        return h.read > 0 || h.write > 0;
    }

    /** True if this thread holds the write side. */
    public boolean isWriteHeldByCurrentThread() {
        return holds.get().write > 0;
    }

    /** Current state and counters of the gate. */
    public GateStats snapshot() {
        monitor.lock();
        try {
            long now = System.nanoTime();
            return new GateStats(activeReaders, waitingReaders, writer != null, waitingWriters,
                writerWaitStarts.isEmpty() ? 0 : TimeUnit.NANOSECONDS.toMillis(now - writerWaitStarts.peekFirst()),
                writeChunks, TimeUnit.NANOSECONDS.toMillis(lastWriteHoldNanos),
                TimeUnit.NANOSECONDS.toMillis(maxWriteHoldNanos), starvedWriters,
                maxReaderWaitChunks, TimeUnit.NANOSECONDS.toMillis(maxReaderWaitNanos));
        } finally {
            monitor.unlock();
        }
    }
}
