// @file_purpose Admin operations of the grep trigram index (ticket 3023): full build from disk (chunked, parallel, cancellable), per-source status, verify against the nodes table and the pending table.
// @keywords GrepIndexAdmin grep_index build status verify drop merge full build from disk parallel addFile cancellable chunked no gate across file IO consistency missing stale duplicate hash mismatch pending rebuild fix ticket 3023
package lynxindex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.stream.Stream;

import lynxindex.GrepPending.Row;

/**
 * What the {@code grep_index} command and the first refresh of a source do on top of {@link GrepIndexMaintainer}. A build never holds
 * the DB gate across file IO: it takes the node list in pages (one short read unit each), reads and indexes the files of a page on
 * a thread pool outside the gate, and finally lets the maintainer's sync pass index what changed meanwhile (the triggers listed those
 * nodes in {@code grep_index_pending}). The manifest says {@code building} until the end, so grep scans such a source.
 */
public final class GrepIndexAdmin {

    private GrepIndexAdmin() {}

    private static final int BUILD_PAGE = 2000;

    /** Outcome of a build. */
    public record BuildResult(String source, long files, long unreadable, int segments, long bytes, long millis) {}

    /** State of one source's index. {@code state} is none, building, complete or corrupt (then {@code note} says why). */
    public record Status(String source, long projectId, String state, long files, long docs, int segments, long deletedDocs,
                         long pending, long bytes, long builtAt, String note) {}

    /** Outcome of a verify of one source; {@code ok} is false when any count of a problem is not 0. */
    public record VerifyResult(String source, String state, long files, long docs, long pending, long missing, long stale,
                               long duplicates, long hashMismatch, boolean ok, String note) {}

    // ---------------------------------------------------------------------------------------------
    // Build
    // ---------------------------------------------------------------------------------------------

    /**
     * Builds the index of {@code proj} from the files on disk, replacing any existing one. Chunked: DB access is one short unit at a
     * time ({@code checkpoint} runs between units), file reads and gram extraction run outside the gate. Stops between pages when the
     * request is cancelled ({@link CancelledException}); the index then stays {@code building}.
     *
     * @param onProgress called with the number of files indexed so far after each page (nullable)
     */
    public static BuildResult build(Projects.Entry proj, Runnable checkpoint, int chunkRows, LongConsumer onProgress)
            throws IOException, SQLException {
        Path dir = GrepIndexMaintainer.dirFor(proj.id());
        if (dir == null) throw new IOException("the database is not a file: no place for a grep index");
        long t0 = System.currentTimeMillis();
        CancelToken cancel = CancelToken.current();
        var lock = GrepIndexMaintainer.lockFor(proj.id());
        lock.lock();
        try {
            GrepIndexMaintainer.dropFiles(dir);
            // From here the nodes are listed after this reset: whatever changes later is pending again and handled by the final sync.
            Database.writeChunk(() -> new GrepPending(Database.getConnection()).deleteByProject(proj.id()));
            checkpoint.run();
            GrepIndexWriter w = new GrepIndexWriter(dir, (int) proj.id());
            Path root = Path.of(proj.path());
            long threshold = GrepScanner.defaultStreamThreshold();
            int window = GrepScanner.defaultWindowBytes();
            int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
            ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "grep-index-build");
                t.setDaemon(true);
                return t;
            });
            AtomicLong files = new AtomicLong(), unreadable = new AtomicLong();
            try {
                long after = 0;
                for (;;) {
                    final long afterId = after;
                    List<Row> page = Database.read(() -> new GrepPending(Database.getConnection()).scannableFiles(proj.id(), afterId, BUILD_PAGE));
                    checkpoint.run();
                    if (page.isEmpty()) break;
                    if (cancel.isCancelled()) {
                        throw new CancelledException("grep index build of '" + proj.name() + "' stopped after " + files.get()
                            + " file(s); it stays unfinished and grep scans the source until the next build");
                    }
                    List<Callable<Void>> tasks = new ArrayList<>();
                    for (Row r : page) {
                        tasks.add(() -> {
                            String rel = GrepIndexMaintainer.relPath(r.path());
                            boolean ok = false;
                            if (r.stateId() != Nodes.STATE_ERROR) {
                                try {
                                    w.addFile(r.nodeId(), r.hash(), rel, root.resolve(rel), threshold, window);
                                    ok = true;
                                } catch (IOException | RuntimeException e) {
                                    // unreadable: an empty entry, like grep sees it
                                }
                            }
                            if (!ok) {
                                unreadable.incrementAndGet();
                                w.add(r.nodeId(), r.hash(), rel, new byte[0]);
                            }
                            files.incrementAndGet();
                            return null;
                        });
                    }
                    for (Future<Void> f : pool.invokeAll(tasks)) f.get();
                    after = page.get(page.size() - 1).nodeId();
                    if (onProgress != null) onProgress.accept(files.get());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelledException("grep index build of '" + proj.name() + "' interrupted");
            } catch (ExecutionException e) {
                Throwable c = e.getCause();
                if (c instanceof IOException io) throw io;
                if (c instanceof RuntimeException re) throw re;
                throw new IOException(c);
            } finally {
                pool.shutdownNow();
            }
            w.finish();
            // Nodes that changed while the files were read are pending: index them now (merge is left to auto-refresh or 'grep_index merge').
            try (GrepIndexMaintainer m = GrepIndexMaintainer.begin(proj, checkpoint, chunkRows, false, false)) {
                if (m != null) m.sync(false);
            }
            GrepIndexFormat.Manifest mf = GrepIndexFormat.Manifest.load(dir);
            return new BuildResult(proj.name(), files.get(), unreadable.get(), mf == null ? 0 : mf.segments.size(), dirSize(dir),
                System.currentTimeMillis() - t0);
        } finally {
            lock.unlock();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Status
    // ---------------------------------------------------------------------------------------------

    public static Status status(Projects.Entry proj) throws SQLException {
        Path dir = GrepIndexMaintainer.dirFor(proj.id());
        long files = Database.read(() -> new GrepPending(Database.getConnection()).countScannable(proj.id()));
        long pending = Database.read(() -> new GrepPending(Database.getConnection()).count(proj.id()));
        if (dir == null) return new Status(proj.name(), proj.id(), "none", files, 0, 0, 0, pending, 0, 0, "no file database");
        try {
            GrepIndexFormat.Manifest mf = GrepIndexFormat.Manifest.load(dir);
            if (mf == null) return new Status(proj.name(), proj.id(), "none", files, 0, 0, 0, pending, 0, 0, null);
            try (GrepIndexStore s = GrepIndexStore.open(dir)) {
                return new Status(proj.name(), proj.id(), s.state(), files, s.liveDocs(), s.segmentCount(), s.deletedDocs(),
                    pending, dirSize(dir), s.builtAt(), null);
            }
        } catch (IOException e) {
            return new Status(proj.name(), proj.id(), "corrupt", files, 0, 0, 0, pending, dirSize(dir), 0, e.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Verify
    // ---------------------------------------------------------------------------------------------

    /**
     * Checks a complete index against the database: every scannable file node (state not skipped) must have exactly one live doc with
     * its hash, or be pending; every live doc must belong to such a node or be pending. {@code deep} also checks every posting list
     * (a full read of the index). A source without an index, or one that is still building, has nothing to verify (grep scans it).
     */
    public static VerifyResult verify(Projects.Entry proj, boolean deep) throws SQLException {
        Path dir = GrepIndexMaintainer.dirFor(proj.id());
        long files = Database.read(() -> new GrepPending(Database.getConnection()).countScannable(proj.id()));
        GrepIndexFormat.Manifest mf;
        try {
            mf = dir == null ? null : GrepIndexFormat.Manifest.load(dir);
        } catch (IOException e) {
            return new VerifyResult(proj.name(), "corrupt", files, 0, 0, 0, 0, 0, 0, false, e.getMessage());
        }
        if (mf == null) return new VerifyResult(proj.name(), "none", files, 0, 0, 0, 0, 0, 0, true, "no index: grep scans this source");
        if (!GrepIndexFormat.STATE_COMPLETE.equals(mf.state)) {
            return new VerifyResult(proj.name(), mf.state, files, 0, 0, 0, 0, 0, 0, true, "index not complete: grep scans this source");
        }
        List<GrepIndexStore.Candidate> live;
        try (GrepIndexStore store = GrepIndexStore.open(dir)) {
            if (deep) store.verify();
            live = store.liveDocList();
        } catch (IOException e) {
            return new VerifyResult(proj.name(), "corrupt", files, 0, 0, 0, 0, 0, 0, false, e.getMessage());
        }
        Map<Long, Long> docHash = new HashMap<>();
        Set<Long> dup = new HashSet<>();
        for (GrepIndexStore.Candidate c : live) if (docHash.put(c.nodeId(), c.hash()) != null) dup.add(c.nodeId());
        Set<Long> pending = new HashSet<>();
        long afterP = 0;
        for (;;) {
            final long a = afterP;
            List<Row> rows = Database.read(() -> new GrepPending(Database.getConnection()).page(proj.id(), a, 5000));
            if (rows.isEmpty()) break;
            for (Row r : rows) pending.add(r.nodeId());
            afterP = rows.get(rows.size() - 1).nodeId();
        }
        long missing = 0, mismatch = 0;
        Set<Long> seen = new HashSet<>();
        long after = 0;
        for (;;) {
            final long a = after;
            List<Row> page = Database.read(() -> new GrepPending(Database.getConnection()).scannableFiles(proj.id(), a, 5000));
            if (page.isEmpty()) break;
            for (Row r : page) {
                seen.add(r.nodeId());
                if (pending.contains(r.nodeId())) continue;
                Long h = docHash.get(r.nodeId());
                if (h == null) missing++;
                else if (h != r.hash()) mismatch++;
            }
            after = page.get(page.size() - 1).nodeId();
        }
        long stale = 0, duplicates = 0;
        for (Long id : docHash.keySet()) if (!seen.contains(id) && !pending.contains(id)) stale++;
        for (Long id : dup) if (!pending.contains(id)) duplicates++;
        boolean ok = missing + stale + duplicates + mismatch == 0;
        return new VerifyResult(proj.name(), mf.state, files, docHash.size(), pending.size(), missing, stale, duplicates, mismatch, ok, null);
    }

    static long dirSize(Path dir) {
        if (dir == null || !Files.exists(dir)) return 0;
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).mapToLong(p -> {
                try { return Files.size(p); } catch (IOException e) { return 0; }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }
}
