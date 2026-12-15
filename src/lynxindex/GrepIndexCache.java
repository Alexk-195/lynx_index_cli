// @file_purpose Process-wide cache of opened grep index stores (ticket 3024): one open store per index directory, reopened when the manifest or a deletion file changed, so a grep call does not reload the gram directory and doc table.
// @keywords GrepIndexCache grep index store cache open reuse manifest token fileKey mtime deletion file reopen lookup candidates lists read unavailable building corrupt per directory lock query tree ticket 3024 3025 3026 open segments warm-up
package lynxindex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Opening a store reads the gram directory and the doc table of every segment (tens of ms to a few hundred ms on a kernel-size
 * source), far more than a lookup costs, so {@link #lookup} keeps the store open. Every lookup first re-reads the small manifest and
 * stats the manifest and the deletion files: when any of them changed (refresh flushed a delta, marked deletions, merged,
 * dropped or rebuilt the index) the old store is closed and a new one opened, so a lookup always sees the index as of its start.
 * One lock per directory serialises lookup, reopen and close, so a reader is never closed under a lookup. Entries of removed
 * sources stay until the process ends (one store each, never looked up again); a changed directory replaces its entry.
 */
public final class GrepIndexCache {

    private GrepIndexCache() {}

    /** A usable answer: the live candidates in path order, the posting lists read for them and the store's shape. */
    public record Lookup(List<GrepIndexStore.Candidate> candidates, long listsRead, int segments, long liveDocs) {}

    /** Outcome of {@link #lookup}: {@code lookup} is set, or {@code unavailable} says why the index cannot be used (no index, building, corrupt). */
    public record Outcome(Lookup lookup, String unavailable) {}

    private static final class Entry {
        GrepIndexStore store;
        String token;
    }

    private static final Map<Path, Entry> ENTRIES = new ConcurrentHashMap<>();

    /**
     * Candidates of the index in {@code dir} for the query tree (ticket 3025; a plain literal is a one-leaf tree). Never throws for a damaged or half-written index: that is reported as
     * {@code unavailable} so the caller scans (the index must never make grep fail).
     */
    public static Outcome lookup(Path dir, GrepQueryTree tree, int maxLists) {
        Entry e = ENTRIES.computeIfAbsent(dir.toAbsolutePath().normalize(), k -> new Entry());
        synchronized (e) {
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) { // a merge or rebuild between manifest read and open: one retry
                try {
                    String reason = ensureOpen(e, dir);
                    if (reason != null) return new Outcome(null, reason);
                    GrepIndexStore s = e.store;
                    long before = 0;
                    for (GrepIndexReader r : s.readers()) before += r.readCount();
                    List<GrepIndexStore.Candidate> c = s.candidates(tree, maxLists);
                    if (c == null) return new Outcome(null, "no literal of 3+ bytes in the pattern");
                    long after = 0;
                    for (GrepIndexReader r : s.readers()) after += r.readCount();
                    return new Outcome(new Lookup(c, after - before, s.segmentCount(), s.liveDocs()), null);
                } catch (IOException | RuntimeException ex) {
                    drop(e);
                    last = ex instanceof IOException io ? io : new IOException(ex);
                }
            }
            return new Outcome(null, "index unreadable: " + (last == null ? "?" : last.getMessage()));
        }
    }

    /** One segment's posting area (absolute file offset and length), for {@link #open}. */
    public record Segment(Path file, long postingsOffset, long postingsLength) {}

    /**
     * Opens (or reuses) the store of {@code dir} like a lookup would, so the first grep finds it open (ticket 3026 warm-up), and returns the
     * posting areas of its segments. Empty for a missing, building or damaged index. Holds the directory lock only while opening, not while
     * the caller reads the posting areas.
     */
    public static List<Segment> open(Path dir) {
        Entry e = ENTRIES.computeIfAbsent(dir.toAbsolutePath().normalize(), k -> new Entry());
        synchronized (e) {
            try {
                if (ensureOpen(e, dir) != null) return List.of();
                List<Segment> out = new java.util.ArrayList<>();
                for (GrepIndexReader r : e.store.readers()) out.add(new Segment(r.file(), r.postingsOffset(), r.postingsLength()));
                return out;
            } catch (IOException | RuntimeException ex) {
                drop(e);
                return List.of();
            }
        }
    }

    /** Makes {@code e.store} the current complete store of {@code dir} (caller holds the entry lock); null when usable, else why not. */
    private static String ensureOpen(Entry e, Path dir) throws IOException {
        GrepIndexFormat.Manifest m = GrepIndexFormat.Manifest.load(dir);
        if (m == null) { drop(e); return "no index"; }
        if (!GrepIndexFormat.STATE_COMPLETE.equals(m.state)) { drop(e); return "index is " + m.state; }
        String token = token(dir, m);
        if (e.store == null || !token.equals(e.token)) {
            drop(e);
            e.store = GrepIndexStore.open(dir);
            e.token = token;
            if (e.store == null) return "no index";
        }
        return null;
    }

    private static void drop(Entry e) {
        if (e.store != null) {
            try { e.store.close(); } catch (IOException ignored) { /* nothing to recover */ }
            e.store = null;
            e.token = null;
        }
    }

    /** Identity of the index state: manifest content plus inode, mtime and size of the manifest and of each segment's deletion file. */
    private static String token(Path dir, GrepIndexFormat.Manifest m) throws IOException {
        StringBuilder sb = new StringBuilder(stamp(dir.resolve(GrepIndexFormat.MANIFEST)));
        sb.append('|').append(m.state).append('|').append(m.builtAt);
        for (String seg : m.segments) {
            sb.append('|').append(seg).append(':').append(stamp(dir.resolve(seg))).append(':')
              .append(stamp(dir.resolve(GrepIndexFormat.deletionName(seg))));
        }
        return sb.toString();
    }

    private static String stamp(Path f) throws IOException {
        try {
            BasicFileAttributes a = Files.readAttributes(f, BasicFileAttributes.class);
            return a.fileKey() + "/" + a.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS) + "/" + a.size();
        } catch (NoSuchFileException e) {
            return "-";
        }
    }
}
