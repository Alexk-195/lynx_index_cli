// @file_purpose One source's grep index directory (ticket 3022): manifest, segment readers, per-segment deletion bitsets, candidates across segments in path order, merge policy and merge.
// @keywords GrepIndexStore manifest segments deletion bitset markDeleted candidates across segments path order needsMerge merge 8 segments 20 percent deleted atomic replace building complete grepidx query tree ticket 3022 3025
package lynxindex;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Set;

import lynxindex.GrepIndexFormat.CorruptException;

/**
 * Read/maintenance view of {@code <database_name>.grepidx/<project_id>/}: the segments listed in {@code manifest.json}, each with its
 * deletion bitset. Maintained by {@link GrepIndexMaintainer} (refresh, ticket 3023); grep reads it through {@link GrepIndexCache} (ticket 3024).
 */
public final class GrepIndexStore implements Closeable {

    /** Merge when a source has more segments than this ... */
    public static final int MAX_SEGMENTS = 8;
    /** ... or more than this share of its docs is deleted. */
    public static final double MAX_DELETED_SHARE = 0.20;

    /** A doc that may contain the literal. */
    public record Candidate(long nodeId, long hash, String path) {}

    private final Path dir;
    private final GrepIndexFormat.Manifest manifest;
    private final List<GrepIndexReader> readers = new ArrayList<>();
    private final List<BitSet> deleted = new ArrayList<>();

    private GrepIndexStore(Path dir, GrepIndexFormat.Manifest manifest) {
        this.dir = dir;
        this.manifest = manifest;
    }

    /** Opens the directory; null when it has no manifest. Throws {@link CorruptException} when any listed file is damaged or missing. */
    public static GrepIndexStore open(Path dir) throws IOException {
        GrepIndexFormat.Manifest m = GrepIndexFormat.Manifest.load(dir);
        if (m == null) return null;
        GrepIndexStore s = new GrepIndexStore(dir, m);
        try {
            s.loadSegments();
        } catch (IOException | RuntimeException e) {
            s.close();
            throw e;
        }
        return s;
    }

    private void loadSegments() throws IOException {
        for (String name : manifest.segments) {
            Path f = dir.resolve(name);
            if (!Files.exists(f)) throw new CorruptException("segment listed in the manifest is missing: " + f);
            GrepIndexReader r = GrepIndexReader.open(f);
            readers.add(r);
            deleted.add(GrepIndexFormat.readDeletions(dir.resolve(GrepIndexFormat.deletionName(name)), r.docCount()));
        }
    }

    public boolean isComplete() { return GrepIndexFormat.STATE_COMPLETE.equals(manifest.state); }
    public String state() { return manifest.state; }
    public int segmentCount() { return readers.size(); }
    public List<GrepIndexReader> readers() { return List.copyOf(readers); }

    public int totalDocs() {
        int n = 0;
        for (GrepIndexReader r : readers) n += r.docCount();
        return n;
    }

    public int deletedDocs() {
        int n = 0;
        for (BitSet b : deleted) n += b.cardinality();
        return n;
    }

    public int liveDocs() { return totalDocs() - deletedDocs(); }

    /** True when the merge policy asks for a merge: more than {@link #MAX_SEGMENTS} segments or more than 20% deleted docs. */
    public boolean needsMerge() {
        int total = totalDocs();
        return readers.size() > MAX_SEGMENTS || (total > 0 && deletedDocs() > MAX_DELETED_SHARE * total);
    }

    /** Marks every doc with one of the node ids as deleted (all segments) and rewrites the changed deletion files atomically; returns the number of docs newly marked. */
    public int markDeleted(Set<Long> nodeIds) throws IOException {
        return markDeleted(nodeIds, readers.size());
    }

    /** As {@link #markDeleted(Set)} but only in the first {@code segments} segments (creation order): the older ones, not the delta just written. */
    public int markDeleted(Set<Long> nodeIds, int segments) throws IOException {
        int changed = 0;
        for (int s = 0; s < Math.min(segments, readers.size()); s++) {
            GrepIndexReader r = readers.get(s);
            BitSet next = (BitSet) deleted.get(s).clone();
            int c = 0;
            for (int o = 0; o < r.docCount(); o++) {
                if (!next.get(o) && nodeIds.contains(r.nodeId(o))) { next.set(o); c++; }
            }
            if (c > 0) {
                GrepIndexFormat.writeDeletions(dir.resolve(GrepIndexFormat.deletionName(manifest.segments.get(s))), r.docCount(), next);
                deleted.set(s, next);
                changed += c;
            }
        }
        return changed;
    }

    public int markDeleted(long nodeId) throws IOException { return markDeleted(Set.of(nodeId)); }

    /**
     * Live candidates of all segments for the literal, in path (UTF-8 byte) order, or null when the literal is under 3 bytes
     * (not applicable: scan instead). A doc that is not listed here cannot contain the literal; a listed doc may.
     */
    public List<Candidate> candidates(byte[] literal, boolean asciiIgnoreCase, int maxLists) throws IOException {
        if (literal == null || literal.length < 3) return null;
        return candidates(GrepQueryTree.ofBytes(literal, asciiIgnoreCase), maxLists);
    }

    /** As {@link #candidates(byte[], boolean, int)} for a query tree (ticket 3025); null when the tree is ANY (scan instead). */
    public List<Candidate> candidates(GrepQueryTree tree, int maxLists) throws IOException {
        if (!tree.usable()) return null;
        record Keyed(byte[] key, Candidate c) {}
        List<Keyed> out = new ArrayList<>();
        for (int s = 0; s < readers.size(); s++) {
            GrepIndexReader r = readers.get(s);
            int[] ords = r.candidates(tree, maxLists);
            if (ords == null) return null;
            for (int o : ords) {
                if (deleted.get(s).get(o)) continue;
                out.add(new Keyed(r.pathBytes(o), new Candidate(r.nodeId(o), r.hash(o), r.path(o))));
            }
        }
        out.sort((a, b) -> Arrays.compareUnsigned(a.key(), b.key()));
        List<Candidate> res = new ArrayList<>(out.size());
        for (Keyed k : out) res.add(k.c());
        return res;
    }

    /** Every live doc of all segments (deleted ones left out), in segment order: used by {@code grep_index verify}. */
    public List<Candidate> liveDocList() {
        List<Candidate> out = new ArrayList<>();
        for (int s = 0; s < readers.size(); s++) {
            GrepIndexReader r = readers.get(s);
            for (int o = 0; o < r.docCount(); o++) {
                if (!deleted.get(s).get(o)) out.add(new Candidate(r.nodeId(o), r.hash(o), r.path(o)));
            }
        }
        return out;
    }

    public long builtAt() { return manifest.builtAt; }

    /** Checks the postings CRC and every list of every segment. */
    public void verify() throws IOException {
        for (GrepIndexReader r : readers) r.verify();
    }

    /**
     * Merges all segments into one, dropping deleted docs: the new segment is written under a temp name, renamed, the manifest is
     * replaced atomically, then the old segment and deletion files are removed. A crash before the manifest replace leaves the old index intact.
     */
    public void merge() throws IOException {
        if (readers.isEmpty()) return;
        int projectId = readers.get(0).projectId();
        int segNo = manifest.nextSegment;
        String name = GrepIndexFormat.segmentName(segNo);
        Path tmp = dir.resolve(name + ".tmp");
        GrepIndexWriter.mergeSegments(readers, deleted, projectId, tmp);
        GrepIndexFormat.moveAtomic(tmp, dir.resolve(name));
        List<String> old = new ArrayList<>(manifest.segments);
        manifest.segments.clear();
        manifest.segments.add(name);
        manifest.nextSegment = segNo + 1;
        manifest.save(dir);
        for (GrepIndexReader r : readers) r.close();
        readers.clear();
        deleted.clear();
        for (String o : old) {
            Files.deleteIfExists(dir.resolve(o));
            Files.deleteIfExists(dir.resolve(GrepIndexFormat.deletionName(o)));
        }
        loadSegments();
    }

    @Override public void close() throws IOException {
        for (GrepIndexReader r : readers) r.close();
        readers.clear();
    }
}
