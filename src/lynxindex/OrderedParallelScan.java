// @file_purpose Generic order-preserving parallel pipeline: bounded thread pool works ahead in a sliding window, results are consumed strictly in input order with early stop.
// @keywords OrderedParallelScan sliding window ordered merge bounded thread pool future cancel early stop deterministic order shared by grep tickets 1880 1890
package lynxindex;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Runs a worker over lazily supplied items on a fixed thread pool and hands the results to a
 * single consumer thread (the caller) strictly in input order. At most {@code 4 x threads} items
 * are in flight, so memory is bounded however many items the iterator yields. Extracted from
 * {@link GrepScanner} (ticket 1870) so {@code grep} uses it.
 */
public final class OrderedParallelScan {

    private OrderedParallelScan() {}

    /**
     * Feeds {@code items} through {@code worker} in parallel and offers each result, in input order,
     * to {@code consumer}. A worker that throws contributes no result (skipped silently). Stops and
     * cancels pending work as soon as the consumer returns false.
     *
     * <p>Cancellation (ticket 1973): the caller's {@link CancelToken#current() cancel token} is
     * polled before each result and every {@value #CANCEL_POLL_MS} ms while waiting for one, so a
     * cancel stops the scan within about one poll even while a worker is busy with a large item.
     * The scan then cancels the pending work and throws {@link CancelledException}.
     *
     * @param threadName name given to the (daemon) worker threads
     * @param consumer   called on the calling thread; return false to stop the scan
     */
    public static <I, R> void run(Iterator<I> items, int threads, String threadName,
                                  Function<I, R> worker, Predicate<R> consumer) {
        run(items, threads, threadName, 0L, worker, consumer);
    }

    /** Thrown by {@link #run} when its wall-time deadline passes before the scan finished. */
    public static final class DeadlineException extends RuntimeException {
        DeadlineException() { super("scan deadline reached", null, false, false); }
    }

    /**
     * Like {@link #run(Iterator, int, String, Function, Predicate)} with a wall-time bound
     * (ticket 2300): once {@code System.nanoTime()} passes {@code deadlineNanoTime} (0 = none) the
     * pending work is cancelled (workers are interrupted) and {@link DeadlineException} is thrown.
     * Results already consumed stay with the caller.
     */
    public static <I, R> void run(Iterator<I> items, int threads, String threadName, long deadlineNanoTime,
                                  Function<I, R> worker, Predicate<R> consumer) {
        int window = Math.max(4, threads * 4);
        CancelToken cancel = CancelToken.current();
        ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, threadName);
            t.setDaemon(true);
            return t;
        });
        ArrayDeque<Future<R>> pending = new ArrayDeque<>();
        try {
            while (true) {
                while (pending.size() < window && items.hasNext()) {
                    I item = items.next();
                    pending.add(pool.submit(() -> worker.apply(item)));
                }
                Future<R> f = pending.poll();
                if (f == null) break;
                R r;
                try {
                    r = awaitResult(f, cancel, deadlineNanoTime);
                } catch (ExecutionException e) {
                    continue;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (!consumer.test(r)) break;
            }
        } finally {
            for (Future<R> f : pending) f.cancel(true);
            pool.shutdownNow();
        }
    }

    /** Poll interval of the cancel token while a result is outstanding. */
    static final long CANCEL_POLL_MS = 50;

    private static <R> R awaitResult(Future<R> f, CancelToken cancel, long deadlineNanoTime)
            throws ExecutionException, InterruptedException {
        while (true) {
            cancel.throwIfCancelled();
            if (deadlineNanoTime != 0 && System.nanoTime() - deadlineNanoTime > 0) throw new DeadlineException();
            try {
                return f.get(CANCEL_POLL_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // still running: poll the token again
            }
        }
    }
}
