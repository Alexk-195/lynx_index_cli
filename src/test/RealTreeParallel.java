// @file_purpose Test helper: runs the per-file body of a real-tree extractor test on several threads, one set of tree-sitter parsers per thread
// @keywords RealTreeParallel forEachFile real tree extractor test parallel threads TsParser per thread ticket 3360
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The "every file of a real tree extracts without failure and without a duplicate key" tests walk thousands of files and
 * were the longest tests of the suite (ticket 3360). A {@code TsParser} is not shared between threads, so every worker thread
 * opens its own parsers and takes every n-th file; the body does exactly what the sequential loop did (its own assertions,
 * failures collected by the caller in a synchronized list, counters in atomics).
 */
final class RealTreeParallel {
    private RealTreeParallel() {}

    /** The per-file body; {@code parsers} belong to the calling thread only. */
    interface FileBody<P> {
        void run(P parsers, Path file) throws Exception;
    }

    static int threads() {
        return Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors()));
    }

    static <P extends AutoCloseable> void forEachFile(List<Path> files, Callable<P> newParsers, FileBody<P> body)
            throws Exception {
        int n = Math.min(threads(), Math.max(1, files.size()));
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int w = 0; w < n; w++) {
                final int first = w;
                done.add(pool.submit(() -> {
                    try (P parsers = newParsers.call()) {
                        for (int i = first; i < files.size(); i += n) {
                            body.run(parsers, files.get(i));
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : done) {
                try {
                    f.get();
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof Exception ex) throw ex;
                    if (e.getCause() instanceof Error er) throw er;
                    throw e;
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
