// @file_purpose Item iterator of grep over several sources (ticket 3024): per source either the trigram index candidates merged with the pending files, or today's full node listing; feeds the unchanged GrepScanner.scan.
// @keywords GrepItemSource grep index candidates pending files merge UTF-8 path order ext filter fallback full scan NodeItemIterator profile notes index used reason freshness exactness query tree ticket 3024 3025
package lynxindex;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * Walks the target sources in order and hands out the files to scan. A source with a complete grep index (and a usable literal)
 * contributes {@code (index candidates minus pending nodes) + (pending file nodes that still exist)} merged by path in UTF-8 byte
 * order, filtered by extension; every other source is listed by {@link NodeItemIterator} exactly as before. The scanner decides
 * every row on the bytes on disk, so the index only narrows the files that are opened: results are identical to a full scan as
 * long as the source's pending set is correct (docs/grep_index.md, exactness rule).
 *
 * <p>Order of reads per source: the pending rows first, then the index state. Refresh flushes the index before it clears pending
 * rows, so an index read after the pending rows is at least as new as they are: a node whose pending row was cleared before we
 * read is described by the index we read. A source is looked up when the scan reaches it, so a {@code --limit} that stops early
 * does not pay for the later sources.
 */
public final class GrepItemSource implements Iterator<GrepScanner.Item>, AutoCloseable {

    /** What happened to one source, for {@code --profile}. {@code reason} is null when the index was used. */
    public static final class Note {
        public final String source;
        public String reason;
        public long candidates, pending, listsRead;
        public int segments;
        public long lookupNanos;
        Note(String source) { this.source = source; }
        public boolean used() { return reason == null; }
    }

    private final Nodes nodes;
    private final GrepPending pendingDao;
    private final List<Projects.Entry> targets;
    private final String rawExt;
    private final String extFilter;
    private final GrepQueryTree tree;   // ANY: no usable literal, every source is scanned
    private final boolean useIndex;
    private int nextTarget = 0;
    private NodeItemIterator scanning;
    private Iterator<GrepScanner.Item> listed;
    private GrepScanner.Item ready;
    private final List<Note> notes = new ArrayList<>();
    /** First SQL failure met while listing, or null. */
    public SQLException failure;
    /** Nanoseconds spent listing nodes (SQL) and in index lookups; for profiling. */
    public long listingNanos, indexNanos;
    /** Number of items handed out so far. */
    public long handedOut;

    /**
     * @param q the compiled query: its index tree (literals, AND, OR; ticket 3025) is what the index is asked for
     * @param useIndex false for {@code index=false}: every source is scanned
     */
    public GrepItemSource(Nodes nodes, GrepPending pending, List<Projects.Entry> targets, String ext, GrepQuery q, boolean useIndex) {
        this.nodes = nodes;
        this.pendingDao = pending;
        this.targets = targets;
        this.rawExt = ext;
        this.extFilter = NodeItemIterator.normalizeExt(ext);
        this.tree = q.indexTree;
        this.useIndex = useIndex;
    }

    /** Number of distinct 3-byte grams the index is asked for (0 when the pattern has no usable literal). */
    public int grams() { return tree.gramCount(); }

    /** One note per source reached so far (sources never reached because the scan stopped early are not listed). */
    public List<Note> notes() { return notes; }

    /** Sources of the call that the scan never reached. */
    public int unreached() { return targets.size() - nextTarget; }

    @Override
    public boolean hasNext() {
        if (ready != null) return true;
        while (true) {
            if (listed != null) {
                if (listed.hasNext()) { ready = listed.next(); return true; }
                listed = null;
            }
            if (scanning != null) {
                boolean more = scanning.hasNext();
                if (more) { ready = scanning.next(); return true; }
                listingNanos += scanning.listingNanos;
                if (scanning.failure != null) failure = scanning.failure;
                try { scanning.close(); } catch (SQLException e) { if (failure == null) failure = e; }
                scanning = null;
                if (failure != null) return false;
            }
            if (nextTarget >= targets.size()) return false;
            Projects.Entry proj = targets.get(nextTarget++);
            Note note = new Note(proj.name());
            notes.add(note);
            long t0 = System.nanoTime();
            try {
                List<GrepScanner.Item> items = useIndex ? indexedItems(proj, note) : null;
                if (items != null) listed = items.iterator();
                else scanning = new NodeItemIterator(nodes, List.of(proj), rawExt);
            } catch (SQLException e) {
                failure = e;
                return false;
            } finally {
                listingNanos += System.nanoTime() - t0 - note.lookupNanos;
            }
        }
    }

    /** The files to scan of one source through its index, or null (with {@code note.reason}) when the source has to be scanned. */
    private List<GrepScanner.Item> indexedItems(Projects.Entry proj, Note note) throws SQLException {
        if (!tree.usable()) { note.reason = "no literal of 3+ bytes in the pattern"; return null; }
        Path dir = GrepIndexMaintainer.dirFor(proj.id());
        if (dir == null) { note.reason = "no database file"; return null; }
        long t0 = System.nanoTime();
        GrepPending.GrepView pending = pendingDao.forGrep(proj.id());          // before the index state, see the class comment
        GrepIndexCache.Outcome o = GrepIndexCache.lookup(dir, tree, GrepIndexReader.DEFAULT_MAX_LISTS);
        note.lookupNanos = System.nanoTime() - t0;
        indexNanos += note.lookupNanos;
        if (o.lookup() == null) { note.reason = o.unavailable(); return null; }
        GrepIndexCache.Lookup l = o.lookup();
        note.listsRead = l.listsRead();
        note.segments = l.segments();
        note.pending = pending.scanPaths().size();

        List<String> paths = new ArrayList<>();
        String prefix = proj.name() + "/";
        for (GrepIndexStore.Candidate c : l.candidates()) {
            if (!pending.nodeIds().contains(c.nodeId())) paths.add(prefix + c.path());
        }
        note.candidates = paths.size();
        List<String> extra = new ArrayList<>(pending.scanPaths());
        extra.sort(GrepGrams::comparePaths);
        List<String> merged = merge(paths, extra);
        List<GrepScanner.Item> items = new ArrayList<>(merged.size());
        for (String p : merged) {
            if (extFilter != null && !extFilter.equals(NodeItemIterator.fileExt(p))) continue;
            items.add(new GrepScanner.Item(p, NodeItemIterator.resolveDiskPath(proj, p)));
        }
        return items;
    }

    /** Merges two path-ordered lists (UTF-8 byte order); a path in both is kept once. */
    static List<String> merge(List<String> a, List<String> b) {
        if (b.isEmpty()) return a;
        List<String> out = new ArrayList<>(a.size() + b.size());
        int i = 0, j = 0;
        while (i < a.size() || j < b.size()) {
            int c = i >= a.size() ? 1 : j >= b.size() ? -1 : GrepGrams.comparePaths(a.get(i), b.get(j));
            if (c < 0) out.add(a.get(i++));
            else if (c > 0) out.add(b.get(j++));
            else { out.add(a.get(i++)); j++; }
        }
        return out;
    }

    @Override
    public GrepScanner.Item next() {
        if (!hasNext()) throw new NoSuchElementException();
        GrepScanner.Item it = ready;
        ready = null;
        handedOut++;
        return it;
    }

    @Override
    public void close() throws SQLException {
        if (scanning != null) { scanning.close(); scanning = null; }
    }
}
