// @file_purpose Keeps one source's grep trigram index current (ticket 3023): index location, per-source lock, delta writer fed by refresh, flush with superseded/removed docs and the pending table, merge, drop.
// @keywords GrepIndexMaintainer grep index maintenance refresh delta segment flush pending table grep_index_pending compare and delete superseded removed deletion bitset merge drop grepidx lock crash safe exactness gate ticket 3023
package lynxindex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;
import java.util.stream.Stream;

import lynxindex.GrepPending.Row;
import lynxindex.GrepPending.Stamp;

/**
 * The exactness rule (docs/grep_index.md): a file node whose index entry may be wrong is in {@code grep_index_pending}, put there by
 * triggers in the transaction that changed it; grep scans pending files in full and ignores their entries. This class writes the
 * index and then clears the pending rows it has dealt with, in that order, so a crash at any point leaves pending rows behind and
 * grep stays exact; the next {@link #sync} indexes them again (a newer entry wins: older entries of the same node are deleted).
 *
 * <p>One instance per refresh of a source: {@link #begin} decides the {@link Mode}, {@link #add} takes the bytes {@code Reconciler}
 * already holds for each added or changed file (no second read), {@link #sync} flushes them as one delta segment and brings the
 * pending table in step. Pending files that this run did not see (removed, skipped, error state, changed behind the refresh's
 * back, left over from a crashed run) are handled by the same pass: removed ones lose their entries, the others are read from disk.
 * Index file IO never runs under the DB gate: the gate is taken per short unit ({@link Database#read}, {@link Database#writeChunk})
 * and released before the {@code checkpoint} runs. The per-source lock is held from {@link #begin} to {@link #close}.
 */
public final class GrepIndexMaintainer implements AutoCloseable {

    private static final Logger LOG = Log.get("grepindex");

    /** What this run does with the index. */
    public enum Mode {
        /** A complete index exists: delta segment, superseded and removed docs, pending rows cleared. */
        DELTA,
        /** A new source: this run sees every file, so its delta is the whole index; it is marked complete at the end. */
        SCRATCH,
        /** No usable index and this run cannot make one (scoped, or the source existed): the caller runs a full build. */
        NONE
    }

    /** What {@link #sync} did. */
    public record SyncResult(int docsWritten, int docsRemoved, int pendingCleared, long pendingLeft, boolean merged, String error) {
        static SyncResult none() { return new SyncResult(0, 0, 0, 0, false, null); }
    }

    private static final int PAGE = 5000;
    private static final ConcurrentHashMap<Long, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private final Projects.Entry proj;
    private final Runnable checkpoint;
    private final int chunkRows;
    private final Path dir;
    private final ReentrantLock lock;
    private Mode mode = Mode.NONE;
    private GrepIndexWriter writer;
    /** Number of segments that existed before this run wrote its first one; -1 while no writer was opened. */
    private int segmentsBefore = -1;
    private final Map<Long, Stamp> added = new HashMap<>();
    private boolean failed;
    private boolean closed;

    private GrepIndexMaintainer(Projects.Entry proj, Runnable checkpoint, int chunkRows, Path dir) {
        this.proj = proj;
        this.checkpoint = checkpoint;
        this.chunkRows = chunkRows;
        this.dir = dir;
        this.lock = lockFor(proj.id());
    }

    // ---------------------------------------------------------------------------------------------
    // Location and lock
    // ---------------------------------------------------------------------------------------------

    /** {@code <database_name>.grepidx} next to the database file; null for an in-memory or unset database. */
    public static Path rootDir() {
        String db = Database.getPath();
        if (db == null || db.isBlank() || db.startsWith(":memory:") || db.startsWith("file::memory:")) return null;
        Path p = Path.of(db).toAbsolutePath();
        String name = p.getFileName().toString();
        if (name.endsWith(".db")) name = name.substring(0, name.length() - 3);
        return p.resolveSibling(name + ".grepidx");
    }

    /** Index directory of one source ({@code <database_name>.grepidx/<project_id>/}), or null when there is no file database. */
    public static Path dirFor(long projectId) {
        Path root = rootDir();
        return root == null ? null : root.resolve(Long.toString(projectId));
    }

    /** The in-process lock that serialises every writer of one source's index (refresh, build, drop, merge). */
    public static ReentrantLock lockFor(long projectId) {
        return LOCKS.computeIfAbsent(projectId, k -> new ReentrantLock());
    }

    /** Path of a node relative to the source root: the node path without its source name prefix (what the index stores). */
    public static String relPath(String nodePath) {
        int i = nodePath.indexOf('/');
        return i < 0 ? "" : nodePath.substring(i + 1);
    }

    // ---------------------------------------------------------------------------------------------
    // One refresh run
    // ---------------------------------------------------------------------------------------------

    /**
     * Starts the index side of a refresh of {@code proj} and takes the source's index lock (released by {@link #close}). Returns null
     * when there is no file database. {@code scoped} is true for a refresh narrowed to a subfolder, {@code freshSource} when the
     * source had no file nodes before this run.
     */
    public static GrepIndexMaintainer begin(Projects.Entry proj, Runnable checkpoint, int chunkRows, boolean scoped, boolean freshSource)
            throws IOException {
        Path dir = dirFor(proj.id());
        if (dir == null) return null;
        GrepIndexMaintainer m = new GrepIndexMaintainer(proj, checkpoint, chunkRows, dir);
        m.lock.lock();
        try {
            m.mode = m.decideMode(scoped, freshSource);
        } catch (IOException | RuntimeException e) {
            m.close();
            throw e;
        }
        return m;
    }

    private Mode decideMode(boolean scoped, boolean freshSource) throws IOException {
        GrepIndexFormat.Manifest mf;
        try {
            mf = GrepIndexFormat.Manifest.load(dir);
        } catch (GrepIndexFormat.CorruptException e) {
            LOG.warning("Grep index of source '" + proj.name() + "' has an unreadable manifest (" + e.getMessage() + "); it is rebuilt");
            dropFiles(dir);
            mf = null;
        }
        if (mf != null && GrepIndexFormat.STATE_COMPLETE.equals(mf.state)) return Mode.DELTA;
        if (!scoped && freshSource) {
            dropFiles(dir); // an unfinished earlier build is replaced
            writer = new GrepIndexWriter(dir, (int) proj.id());
            segmentsBefore = 0;
            return Mode.SCRATCH;
        }
        return Mode.NONE;
    }

    public Mode mode() { return mode; }

    /** True when the caller should run a full {@link GrepIndexAdmin#build} after the reconcile (no usable index, unscoped run). */
    public boolean needsBuild() { return mode == Mode.NONE; }

    /**
     * Adds one file that this run added or changed, from the raw bytes {@code Reconciler} read; call it after the file's transaction
     * committed. {@code hash} and {@code size} are what that transaction stored in {@code nodes}. An index IO error is logged once
     * and switches this run's index writing off (the pending rows stay, so nothing becomes inexact).
     */
    public void add(long nodeId, long hash, long size, String nodePath, byte[] raw) {
        if (failed || mode == Mode.NONE) return;
        try {
            writer().add(nodeId, hash, relPath(nodePath), TextFileReader.grepView(raw));
            added.put(nodeId, new Stamp(nodeId, true, Nodes.TYPE_FILE, Nodes.STATE_INDEXED, hash, size));
        } catch (IOException | RuntimeException e) {
            fail(e);
        }
    }

    private GrepIndexWriter writer() throws IOException {
        if (writer == null) {
            GrepIndexFormat.Manifest mf = GrepIndexFormat.Manifest.load(dir);
            segmentsBefore = mf == null ? 0 : mf.segments.size();
            writer = GrepIndexWriter.append(dir, (int) proj.id());
        }
        return writer;
    }

    private void fail(Exception e) {
        if (!failed) LOG.warning("Grep index of source '" + proj.name() + "' was not updated (" + e + "); its pending files are scanned until the next refresh");
        failed = true;
    }

    /**
     * Writes the delta segment, deletes the superseded and removed entries, clears the pending rows this run dealt with and, when
     * {@code allowMerge}, merges the segments if the policy asks for it. Never throws for an index IO or SQL error (the index is a
     * derived sidecar; pending rows keep grep exact): the error is returned. A cancellation or pause {@link RuntimeException} from the
     * checkpoint propagates after the lock is released by {@link #close}.
     */
    public SyncResult sync(boolean allowMerge) {
        if (mode == Mode.NONE) return SyncResult.none();
        if (failed) return new SyncResult(0, 0, 0, pendingLeft(), false, "index writing failed earlier in this run");
        CancelToken cancel = CancelToken.current();
        int written = 0, removed = 0, cleared = 0;
        try {
            Set<Long> supersede = new HashSet<>(added.keySet());
            List<Stamp> clearable = new ArrayList<>();
            long after = 0;
            boolean stopped = false;
            for (;;) {
                if (cancel.isCancelled()) { stopped = true; break; }
                final long afterId = after;
                List<Row> rows = read(() -> new GrepPending(Database.getConnection()).page(proj.id(), afterId, PAGE));
                if (rows.isEmpty()) break;
                for (Row r : rows) {
                    after = r.nodeId();
                    Stamp st = added.get(r.nodeId());
                    if (st != null) {
                        // Indexed from this run's bytes: clear only while the node still has that content.
                        if (r.present() && r.typeId() == st.typeId() && r.hash() == st.hash() && r.size() == st.size()) clearable.add(Stamp.of(r));
                        written++;
                        continue;
                    }
                    supersede.add(r.nodeId());
                    if (!r.indexable()) {
                        removed++; // gone, skipped or no longer a file: no entry
                        clearable.add(Stamp.of(r));
                        continue;
                    }
                    addFromDisk(r);
                    written++;
                    clearable.add(Stamp.of(r));
                }
            }
            if (mode == Mode.SCRATCH) {
                if (!stopped) writer().finish(); else writer().flush();
            } else if (writer != null) {
                writer.flush();
            }
            if (!supersede.isEmpty() && mode == Mode.DELTA) markSuperseded(supersede);
            cleared = clearPending(clearable);
            boolean merged = allowMerge && mode == Mode.DELTA && maybeMerge(written + removed > 0);
            return new SyncResult(written, removed, cleared, pendingLeft(), merged, null);
        } catch (IOException | SQLException | RuntimeException e) {
            if (e instanceof RuntimeException re && isCancellation(re)) throw re;
            fail(e);
            return new SyncResult(written, removed, cleared, -1, false, e.toString());
        }
    }

    private static boolean isCancellation(RuntimeException e) {
        // CancelledException: request cancelled; RuntimeException(InterruptedException): the background checkpoint's way to stop a task.
        return e instanceof java.util.concurrent.CancellationException || e.getCause() instanceof InterruptedException
            || Thread.currentThread().isInterrupted();
    }

    /** Reads a pending file from disk and adds it (an unreadable or error-state file is an empty entry: it matches nothing, like in grep). */
    private void addFromDisk(Row r) throws IOException {
        String rel = relPath(r.path());
        long hash = r.hash();
        if (r.stateId() != Nodes.STATE_ERROR) {
            Path file = Path.of(proj.path()).resolve(rel);
            try {
                writer().addFile(r.nodeId(), hash, rel, file, GrepScanner.defaultStreamThreshold(), GrepScanner.defaultWindowBytes());
                return;
            } catch (IOException | RuntimeException e) {
                LOG.fine("Grep index: cannot read " + file + " (" + e + "); indexed as empty");
            }
        }
        writer().add(r.nodeId(), hash, rel, new byte[0]);
    }

    private void markSuperseded(Set<Long> ids) throws IOException {
        int k = segmentsBefore < 0 ? Integer.MAX_VALUE : segmentsBefore;
        if (k == 0) return;
        try (GrepIndexStore store = GrepIndexStore.open(dir)) {
            if (store != null) store.markDeleted(ids, k);
        }
    }

    private int clearPending(List<Stamp> clearable) throws SQLException {
        int n = 0;
        for (int from = 0; from < clearable.size(); from += chunkRows) {
            List<Stamp> batch = clearable.subList(from, Math.min(clearable.size(), from + chunkRows));
            int[] c = {0};
            write(() -> c[0] = new GrepPending(Database.getConnection()).clear(batch));
            n += c[0];
        }
        return n;
    }

    private boolean maybeMerge(boolean flushed) throws IOException {
        if (!flushed) return false;
        try (GrepIndexStore store = GrepIndexStore.open(dir)) {
            if (store == null || !store.needsMerge()) return false;
            store.merge();
            return true;
        }
    }

    private long pendingLeft() {
        try {
            return read(() -> new GrepPending(Database.getConnection()).count(proj.id()));
        } catch (SQLException e) {
            return -1;
        }
    }

    /**
     * Brings the index of a source in step after a single-file write ({@code index_file}, {@code index_remove}): handles every pending
     * row of the source. No-op when the source has no complete index (its first refresh builds one). Never throws for an index error;
     * it returns the error text, or null.
     */
    public static String catchUp(long projectId, int chunkRows) {
        try {
            Projects.Entry p = Database.read(() -> new Projects(Database.getConnection()).findById(projectId));
            if (p == null) return null;
            try (GrepIndexMaintainer m = begin(p, () -> { }, chunkRows, true, false)) {
                return m == null || m.mode() != Mode.DELTA ? null : m.sync(false).error();
            }
        } catch (IOException | SQLException e) {
            return e.toString();
        }
    }

    /** Merges the source's segments when the policy asks for it (or {@code force}); false when nothing was merged. Takes the lock itself. */
    public static boolean merge(long projectId, boolean force) throws IOException {
        Path dir = dirFor(projectId);
        if (dir == null) return false;
        ReentrantLock l = lockFor(projectId);
        l.lock();
        try {
            GrepIndexFormat.Manifest mf = GrepIndexFormat.Manifest.load(dir);
            if (mf == null || !GrepIndexFormat.STATE_COMPLETE.equals(mf.state)) return false;
            try (GrepIndexStore store = GrepIndexStore.open(dir)) {
                if (store == null || (!force && !store.needsMerge()) || store.segmentCount() == 0) return false;
                store.merge();
                return true;
            }
        } finally {
            l.unlock();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Drop
    // ---------------------------------------------------------------------------------------------

    /** Deletes a source's index directory and its pending rows (source removed, or {@code grep_index drop}). Takes the lock itself. */
    public static void drop(long projectId, Runnable checkpoint) throws IOException, SQLException {
        Path dir = dirFor(projectId);
        ReentrantLock l = lockFor(projectId);
        l.lock();
        try {
            if (dir != null) dropFiles(dir);
            Database.writeChunk(() -> new GrepPending(Database.getConnection()).deleteByProject(projectId));
            checkpoint.run();
        } finally {
            l.unlock();
        }
    }

    /** Deletes an index directory with everything in it. */
    static void dropFiles(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Gate units
    // ---------------------------------------------------------------------------------------------

    private <T> T read(Database.TxAction<T> action) throws SQLException {
        T r = Database.read(action);
        checkpoint.run();
        return r;
    }

    private void write(Database.TxVoid action) throws SQLException {
        Database.writeChunk(action);
        checkpoint.run();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        lock.unlock();
    }
}
