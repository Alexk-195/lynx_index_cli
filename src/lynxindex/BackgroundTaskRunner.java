// @file_purpose Runs background tasks sequentially in a daemon thread; coordinates with foreground via pause/resume and the DB gate
// @keywords TaskHandle submit getCurrentTask pause resume checkpoint workerLoop withGate WorkerState LinkedBlockingQueue
package lynxindex;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

public class BackgroundTaskRunner {

    private static final Logger LOG = Log.get("background_task_runner");

    /** Bounded wait for {@link #pause()} to observe the worker parked or idle (ticket 1591: <= 1s). */
    private static final long PAUSE_TIMEOUT_MS = 1000;

    public static final class TaskHandle {
        private final BackgroundTask task;
        private final CountDownLatch latch = new CountDownLatch(1);
        private final AtomicBoolean completed = new AtomicBoolean(false);
        private volatile Throwable error;

        TaskHandle(BackgroundTask task) {
            this.task = task;
        }

        public void await() throws InterruptedException {
            latch.await();
        }

        public boolean await(long timeoutMs) throws InterruptedException {
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        public boolean isDone() {
            return latch.getCount() == 0;
        }

        public Throwable getError() {
            return error;
        }

        public BackgroundTask getTask() {
            return task;
        }

        void complete(Throwable error) {
            if (completed.compareAndSet(false, true)) {
                this.error = error;
                latch.countDown();
            }
        }
    }

    /**
     * A unit of DB work a background task performs while holding the gate, for
     * {@link #withGate}. May return a value and may throw any checked exception.
     */
    @FunctionalInterface
    public interface Unit<T> {
        T run() throws Exception;
    }

    /** Void counterpart of {@link Unit}. */
    @FunctionalInterface
    public interface VoidUnit {
        void run() throws Exception;
    }

    /** Tracks whether the worker is doing DB work, parked at a checkpoint, or between tasks. */
    private enum WorkerState { IDLE, RUNNING, PARKED }

    private final LynxIndexCLI cli;
    private final LinkedBlockingQueue<TaskHandle> queue = new LinkedBlockingQueue<>();
    private final ConcurrentHashMap<String, BackgroundTask> lastTaskByName = new ConcurrentHashMap<>();
    private volatile BackgroundTask currentTask;
    private Thread workerThread;
    private volatile boolean running = true;
    private boolean paused = false;
    private int pauseRequests = 0;
    private WorkerState state = WorkerState.IDLE;

    public BackgroundTaskRunner(LynxIndexCLI cli) {
        this.cli = cli;
    }

    /**
     * Runs one unit of background DB work as a <b>write chunk</b> under the shared
     * {@link Database} gate, then checks pause/interrupt via {@code checkpoint}. The pattern is:
     * acquire write side -> work -> release (waiting readers run first) -> checkpoint.
     * {@code checkpoint} is called with the gate released, so a task never holds it while
     * parking on pause. Opening and closing a transaction is up to {@code unit}
     * (see {@link lynxindex.refresh.RefreshDb#gatedTransaction}).
     */
    public static <T> T withGate(Runnable checkpoint, Unit<T> unit) throws Exception {
        Database.acquireWrite();
        T result;
        try {
            result = unit.run();
        } finally {
            Database.releaseWrite();
        }
        checkpoint.run();
        return result;
    }

    /** Void convenience overload of {@link #withGate(Runnable, Unit)}. */
    public static void withGate(Runnable checkpoint, VoidUnit unit) throws Exception {
        withGate(checkpoint, () -> {
            unit.run();
            return null;
        });
    }

    /**
     * Like {@link #withGate(Runnable, Unit)} but for a unit that only reads: it holds the
     * shared read side, so it runs alongside MCP reads instead of excluding them.
     */
    public static <T> T withReadGate(Runnable checkpoint, Unit<T> unit) throws Exception {
        Database.acquireRead();
        T result;
        try {
            result = unit.run();
        } finally {
            Database.releaseRead();
        }
        checkpoint.run();
        return result;
    }

    public synchronized TaskHandle submit(BackgroundTask task) {
        TaskHandle handle = new TaskHandle(task);
        queue.offer(handle);
        if (workerThread == null) {
            workerThread = new Thread(this::workerLoop, "bg-task-worker");
            workerThread.setDaemon(true);
            workerThread.start();
        }
        return handle;
    }

    public BackgroundTask getCurrentTask() {
        return currentTask;
    }

    public BackgroundTask getLastTask(String name) {
        return lastTaskByName.get(name);
    }

    private void workerLoop() {
        while (running) {
            TaskHandle handle;
            try {
                handle = queue.poll(100, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (handle == null) continue;

            // Honour a pause requested before this task got its first unit of work: without
            // this, a task pulled from the queue while the worker was IDLE would run its first
            // unit unconditionally (checkpoint() is only reached *after* a unit completes),
            // which could stall a foreground request that arrived just ahead of it.
            try {
                checkpoint();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                handle.complete(e);
                break;
            }

            BackgroundTask task = handle.getTask();
            Throwable error = null;
            boolean wasInterrupted = false;
            currentTask = task;
            setState(WorkerState.RUNNING);
            try {
                Runnable checkpointRunnable = () -> {
                    try {
                        checkpoint();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                };
                try {
                    task.run(cli, checkpointRunnable);
                } catch (Throwable t) {
                    error = t;
                    if (isInterruptCause(t)) {
                        wasInterrupted = true;
                    }
                    LOG.log(Level.SEVERE, task.getName() + " failed: " + t.getMessage(), t);
                }
            } finally {
                currentTask = null;
                setState(WorkerState.IDLE);
                lastTaskByName.put(task.getName(), task);
                handle.complete(error);
            }
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        setState(WorkerState.IDLE);
        drainQueue();
    }

    private static boolean isInterruptCause(Throwable t) {
        return t instanceof InterruptedException
            || (t.getCause() instanceof InterruptedException)
            || (Thread.currentThread().isInterrupted());
    }

    private void drainQueue() {
        TaskHandle pending;
        while ((pending = queue.poll()) != null) {
            pending.complete(new InterruptedException("BackgroundTaskRunner closed"));
        }
    }

    private synchronized void setState(WorkerState newState) {
        state = newState;
        notifyAll();
    }

    /**
     * Requests that the worker park at its next checkpoint and blocks (bounded, see
     * {@link #PAUSE_TIMEOUT_MS}) until it does, or until it is idle between tasks.
     *
     * <p>Reference-counted so concurrent foreground callers (e.g. overlapping HTTP MCP
     * requests) nest safely: the worker only resumes once every outstanding pause has been
     * matched by a {@link #resume()}.
     *
     * @return true if the worker was observed parked or idle before the bound elapsed
     */
    public synchronized boolean pause() {
        pauseRequests++;
        paused = true;
        long deadlineNanos = System.nanoTime() + PAUSE_TIMEOUT_MS * 1_000_000L;
        while (state == WorkerState.RUNNING) {
            long remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L;
            if (remainingMs <= 0) break;
            try {
                wait(remainingMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return state != WorkerState.RUNNING;
    }

    public synchronized void resume() {
        if (pauseRequests > 0) pauseRequests--;
        if (pauseRequests == 0) {
            paused = false;
            notifyAll();
        }
    }

    /**
     * Called by a background task between units of work. Parks while {@link #paused}, waking
     * periodically to notice an interrupt raised by {@link #close()}; throws
     * {@link InterruptedException} as soon as either the pause loop observes an interrupt or
     * one is already pending on entry, so a task built on {@link #withGate} stops promptly.
     */
    synchronized void checkpoint() throws InterruptedException {
        while (paused) {
            setState(WorkerState.PARKED);
            try {
                wait(100);
            } catch (InterruptedException e) {
                setState(WorkerState.RUNNING);
                throw e;
            }
            if (Thread.currentThread().isInterrupted()) {
                setState(WorkerState.RUNNING);
                throw new InterruptedException("BackgroundTaskRunner closed");
            }
        }
        setState(WorkerState.RUNNING);
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("BackgroundTaskRunner closed");
        }
    }

    public void close() {
        Thread threadToJoin;
        synchronized (this) {
            running = false;
            paused = false;
            pauseRequests = 0;
            notifyAll();
            threadToJoin = workerThread;
        }
        if (threadToJoin != null) {
            threadToJoin.interrupt();
            try {
                threadToJoin.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        drainQueue();
    }
}
