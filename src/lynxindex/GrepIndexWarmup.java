// @file_purpose Background warm-up of the grep trigram index (ticket 3026): opens each source's segments through GrepIndexCache and reads their posting areas sequentially so the first grep after a start does not hit a cold disk.
// @keywords GrepIndexWarmup warm-up cold cache page cache sequential read 8 MB posting area GrepIndexCache background daemon low priority grep_index_warmup start stop shutdown cancel bytes seconds INFO ticket 3026
package lynxindex;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

/**
 * On a cold OS page cache the first grep through the index pays one random read per posting list on a disk that has not seen the files
 * yet (docs/grep_index_analysis/03-cold-cache.md). {@link #requestAll} (process start: HTTP MCP server and TUI) and {@link #request}
 * (after a refresh wrote segments) queue one task on a single low-priority daemon thread that, per source, opens the store through
 * {@link GrepIndexCache#open} (so the first grep reuses it) and then reads each posting area in 8 MB chunks into a scratch buffer, which
 * leaves it in the page cache. Nothing here holds the database gate or the cache lock during file IO, so a grep never waits for the
 * warm-up (it works cold, just slower), and the corpus files are never read. {@link #stop} (CLI close) cancels between chunks.
 * Skipped when {@code grep_index_warmup} is false.
 */
public final class GrepIndexWarmup {

    private static final Logger LOG = Log.get("grep_index_warmup");
    static final int CHUNK = 8 * 1024 * 1024;

    private GrepIndexWarmup() {}

    /** What one warm-up read. */
    public record Result(int sources, int segments, long bytes, double seconds) {}

    private static final java.util.concurrent.atomic.AtomicLong RUNS = new java.util.concurrent.atomic.AtomicLong();
    private static final Object LOCK = new Object();
    private static ExecutorService exec;
    private static AtomicBoolean cancel;

    /** Queues a warm-up of every source's index (all directories under {@code <database_name>.grepidx}); no-op when disabled or no file database. */
    public static void requestAll(LynxIndexConfiguration config) {
        if (!enabled(config)) return;
        Path root = GrepIndexMaintainer.rootDir();
        if (root == null) return;
        submit(root, true);
    }

    /** Queues a warm-up of one source's index directory (a refresh wrote segments); no-op when disabled. */
    public static void request(LynxIndexConfiguration config, Path dir) {
        if (!enabled(config) || dir == null) return;
        submit(dir, false);
    }

    private static boolean enabled(LynxIndexConfiguration config) {
        return config != null && config.get_grep_index_warmup();
    }

    private static void submit(Path path, boolean all) {
        synchronized (LOCK) {
            if (exec == null) {
                cancel = new AtomicBoolean();
                exec = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "grep-index-warmup");
                    t.setDaemon(true);
                    t.setPriority(Thread.MIN_PRIORITY);
                    return t;
                });
            }
            AtomicBoolean c = cancel;
            exec.execute(() -> {
                try {
                    Result r = all ? warmAll(path, c::get) : warm(List.of(path), c::get);
                    if (r.segments() > 0 && !c.get()) {
                        LOG.info(String.format("grep index warm-up: %d source(s), %d segment(s), %.1f MB in %.1f s", r.sources(), r.segments(),
                            r.bytes() / 1048576.0, r.seconds()));
                    }
                    RUNS.incrementAndGet();
                } catch (RuntimeException e) {
                    RUNS.incrementAndGet();
                    LOG.warning("grep index warm-up failed: " + e);
                }
            });
        }
    }

    /** Number of queued warm-ups that have finished since the process started (tests). */
    public static long completedRuns() { return RUNS.get(); }

    /** Cancels a running warm-up (it stops between chunks) and drops queued ones; waits briefly for the thread. Safe to call repeatedly. */
    public static void stop() {
        ExecutorService e;
        synchronized (LOCK) {
            e = exec;
            exec = null;
            if (cancel != null) cancel.set(true);
            cancel = null;
        }
        if (e == null) return;
        e.shutdownNow();
        try {
            e.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    /** Warms every source directory under {@code root}; synchronous (tests, measurements). */
    public static Result warmAll(Path root, BooleanSupplier cancelled) {
        List<Path> dirs = new ArrayList<>();
        if (Files.isDirectory(root)) {
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(root)) {
                for (Path d : ds) if (Files.isDirectory(d)) dirs.add(d);
            } catch (IOException e) {
                // unreadable root: nothing to warm
            }
        }
        dirs.sort(null);
        return warm(dirs, cancelled);
    }

    /** Opens each directory's store through the cache and reads its posting areas; a missing, building or damaged index is skipped. Synchronous. */
    public static Result warm(List<Path> dirs, BooleanSupplier cancelled) {
        long t0 = System.nanoTime();
        int sources = 0, segments = 0;
        long bytes = 0;
        ByteBuffer buf = null;
        for (Path dir : dirs) {
            if (cancelled.getAsBoolean()) break;
            List<GrepIndexCache.Segment> segs = GrepIndexCache.open(dir);
            if (segs.isEmpty()) continue;
            sources++;
            for (GrepIndexCache.Segment s : segs) {
                if (cancelled.getAsBoolean()) break;
                if (buf == null) buf = ByteBuffer.allocateDirect(CHUNK);
                try (FileChannel ch = FileChannel.open(s.file(), StandardOpenOption.READ)) {
                    long pos = s.postingsOffset(), end = Math.min(ch.size(), pos + s.postingsLength());
                    while (pos < end && !cancelled.getAsBoolean()) {
                        buf.clear().limit((int) Math.min(CHUNK, end - pos));
                        int n = ch.read(buf, pos);
                        if (n <= 0) break;
                        pos += n;
                        bytes += n;
                    }
                    segments++;
                } catch (IOException e) {
                    // merged away or damaged meanwhile: grep reports that itself, warming is best effort
                }
            }
        }
        return new Result(sources, segments, bytes, (System.nanoTime() - t0) / 1e9);
    }
}
