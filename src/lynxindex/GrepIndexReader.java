// @file_purpose Reader of one grep trigram index segment (ticket 3022): gram directory and doc table in memory, one positioned read per posting list, candidate selection by rarest-first intersection with ASCII ignore-case variants, and evaluation of a regex query tree (AND/OR, ticket 3025).
// @keywords GrepIndexReader segment candidates query tree AND OR union estimate superset rarest first intersect posting list positioned read FileChannel gram directory doc table maxLists ignore case variants missing gram zero candidates corrupt truncated header CRC verify ticket 3022
package lynxindex;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;

import lynxindex.GrepIndexFormat.CorruptException;

/**
 * One immutable segment. {@link #open} validates the header (magic, version, header CRC, file length, section bounds) and the CRCs of the
 * directory and doc table it reads; the postings are read on demand with one positioned read per list ({@link #readCount}), so
 * concurrent {@code candidates} calls are safe. A reader never looks at deletions: see {@link GrepIndexStore}.
 */
public final class GrepIndexReader implements Closeable {

    /** Candidates are exact for 16 or fewer ordinals: verifying a handful of files is cheaper than decoding more lists. */
    public static final int SMALL_CANDIDATE_SET = 16;
    public static final int DEFAULT_MAX_LISTS = 6;

    private final Path file;
    private final FileChannel ch;
    private final int projectId;
    private final int docCount;
    private final int gramCount;
    private final long postOff, postLen, postCrc;
    private final int[] grams, counts;
    private final long[] offs;
    private final long[] nodeIds, hashes;
    private final byte[][] paths;
    private final AtomicLong reads = new AtomicLong();

    private GrepIndexReader(Path file, FileChannel ch, int projectId, int docCount, int gramCount, long postOff, long postLen, long postCrc,
                            int[] grams, int[] counts, long[] offs, long[] nodeIds, long[] hashes, byte[][] paths) {
        this.file = file; this.ch = ch; this.projectId = projectId; this.docCount = docCount; this.gramCount = gramCount;
        this.postOff = postOff; this.postLen = postLen; this.postCrc = postCrc;
        this.grams = grams; this.counts = counts; this.offs = offs; this.nodeIds = nodeIds; this.hashes = hashes; this.paths = paths;
    }

    /** Opens and validates a segment; throws {@link CorruptException} for a truncated or damaged file. */
    public static GrepIndexReader open(Path file) throws IOException {
        FileChannel ch = FileChannel.open(file, StandardOpenOption.READ);
        try {
            return read(file, ch);
        } catch (IOException | RuntimeException e) {
            ch.close();
            if (e instanceof IOException io) throw io;
            throw new CorruptException("corrupt segment " + file + ": " + e);
        }
    }

    private static void readFully(FileChannel ch, ByteBuffer bb, long pos) throws IOException {
        while (bb.hasRemaining()) {
            int r = ch.read(bb, pos + bb.position());
            if (r < 0) throw new CorruptException("unexpected end of file");
        }
    }

    private static GrepIndexReader read(Path file, FileChannel ch) throws IOException {
        long size = ch.size();
        if (size < GrepIndexFormat.HEADER_SIZE) throw new CorruptException("segment too short (" + size + " bytes): " + file);
        byte[] hb = new byte[GrepIndexFormat.HEADER_SIZE];
        readFully(ch, ByteBuffer.wrap(hb), 0);
        ByteBuffer h = GrepIndexFormat.le(hb);
        if (h.getInt(0) != GrepIndexFormat.MAGIC) throw new CorruptException("bad magic: " + file);
        if ((int) GrepIndexFormat.crc(hb, 0, 124) != h.getInt(124)) throw new CorruptException("header CRC mismatch: " + file);
        int version = h.getInt(4);
        if (version != GrepIndexFormat.FORMAT_VERSION) throw new CorruptException("unsupported format version " + version + ": " + file);
        int projectId = h.getInt(8), docCount = h.getInt(12), gramCount = h.getInt(16);
        long dirOff = h.getLong(24), docOff = h.getLong(32), docLen = h.getLong(40), postOff = h.getLong(48), postLen = h.getLong(56), fileLen = h.getLong(64);
        long dirCrc = h.getInt(72) & 0xffffffffL, docCrc = h.getInt(76) & 0xffffffffL, postCrc = h.getInt(80) & 0xffffffffL;
        if (fileLen != size) throw new CorruptException("segment truncated or extended: header says " + fileLen + " bytes, file has " + size + ": " + file);
        long dirLen = (long) gramCount * GrepIndexFormat.DIR_ENTRY;
        if (docCount < 0 || gramCount < 0 || dirOff != GrepIndexFormat.HEADER_SIZE || docOff != dirOff + dirLen
                || postOff != docOff + docLen || postOff + postLen != fileLen || docLen < 0 || postLen < 0) {
            throw new CorruptException("inconsistent section offsets: " + file);
        }
        if (dirLen > Integer.MAX_VALUE - 16 || docLen > Integer.MAX_VALUE - 16) throw new CorruptException("section too large: " + file);
        byte[] db = new byte[(int) dirLen];
        readFully(ch, ByteBuffer.wrap(db), dirOff);
        if (GrepIndexFormat.crc(db, 0, db.length) != dirCrc) throw new CorruptException("gram directory CRC mismatch: " + file);
        int[] grams = new int[gramCount], counts = new int[gramCount];
        long[] offs = new long[gramCount];
        ByteBuffer d = GrepIndexFormat.le(db);
        for (int i = 0; i < gramCount; i++) {
            grams[i] = d.getInt(); counts[i] = d.getInt(); offs[i] = d.getLong();
            if (grams[i] < 0 || grams[i] >= GrepGrams.GRAMS || counts[i] < 1 || counts[i] > docCount || offs[i] < 0 || offs[i] > postLen
                    || (i > 0 && (grams[i] <= grams[i - 1] || offs[i] < offs[i - 1]))) {
                throw new CorruptException("bad gram directory entry " + i + ": " + file);
            }
        }
        byte[] tb = new byte[(int) docLen];
        readFully(ch, ByteBuffer.wrap(tb), docOff);
        if (GrepIndexFormat.crc(tb, 0, tb.length) != docCrc) throw new CorruptException("doc table CRC mismatch: " + file);
        long[] nodeIds = new long[docCount], hashes = new long[docCount];
        byte[][] paths = new byte[docCount][];
        ByteBuffer t = GrepIndexFormat.le(tb);
        for (int i = 0; i < docCount; i++) {
            if (t.remaining() < 20) throw new CorruptException("doc table too short: " + file);
            nodeIds[i] = t.getLong(); hashes[i] = t.getLong();
            int n = t.getInt();
            if (n < 0 || n > t.remaining()) throw new CorruptException("bad path length in doc table: " + file);
            paths[i] = new byte[n];
            t.get(paths[i]);
        }
        if (t.hasRemaining()) throw new CorruptException("trailing bytes in doc table: " + file);
        return new GrepIndexReader(file, ch, projectId, docCount, gramCount, postOff, postLen, postCrc, grams, counts, offs, nodeIds, hashes, paths);
    }

    public int projectId() { return projectId; }
    public int docCount() { return docCount; }
    public int gramCount() { return gramCount; }
    public long nodeId(int ord) { return nodeIds[ord]; }
    /** {@code nodes.hash} at index time, as written (-1 when the writer was given none). */
    public long hash(int ord) { return hashes[ord]; }
    public byte[] pathBytes(int ord) { return paths[ord]; }
    public String path(int ord) { return new String(paths[ord], java.nio.charset.StandardCharsets.UTF_8); }
    /** Number of positioned posting reads done so far (one per list). */
    public long readCount() { return reads.get(); }
    public Path file() { return file; }
    /** Absolute file offset and length of the postings section (the warm-up reads it sequentially). */
    public long postingsOffset() { return postOff; }
    public long postingsLength() { return postLen; }

    /** Number of docs containing the gram (from the directory, no I/O). */
    public int count(int gram) {
        int i = Arrays.binarySearch(grams, gram);
        return i < 0 ? 0 : counts[i];
    }

    int gramAt(int i) { return grams[i]; }
    int countAt(int i) { return counts[i]; }

    /** Doc ordinals (ascending) of the gram: exactly one positioned read; empty when the gram is not in the directory. */
    public int[] postings(int gram) throws IOException {
        int i = Arrays.binarySearch(grams, gram);
        return i < 0 ? new int[0] : postingsAt(i);
    }

    int[] postingsAt(int i) throws IOException {
        long end = i + 1 < gramCount ? offs[i + 1] : postLen;
        long len = end - offs[i];
        if (len < counts[i] || len > counts[i] * 5L) throw new CorruptException("posting list size mismatch for gram " + grams[i] + ": " + file);
        byte[] b = new byte[(int) len];
        reads.incrementAndGet();
        readFully(ch, ByteBuffer.wrap(b), postOff + offs[i]);
        int[] r = new int[counts[i]];
        int pos = 0, cur = -1;
        for (int k = 0; k < r.length; k++) {
            long v = 0;
            int sh = 0, bb;
            do {
                if (pos >= b.length || sh > 28) throw new CorruptException("bad varint in posting list of gram " + grams[i] + ": " + file);
                bb = b[pos++];
                v |= (long) (bb & 0x7f) << sh;
                sh += 7;
            } while ((bb & 0x80) != 0);
            if (v < 1 || cur + v >= docCount) throw new CorruptException("posting ordinal out of range for gram " + grams[i] + ": " + file);
            cur += (int) v;
            r[k] = cur;
        }
        if (pos != b.length) throw new CorruptException("trailing bytes in posting list of gram " + grams[i] + ": " + file);
        return r;
    }

    /** Reads the whole postings section and checks its CRC and every list; for diagnostics and tests, not for queries. */
    public void verify() throws IOException {
        byte[] b = new byte[(int) postLen];
        readFully(ch, ByteBuffer.wrap(b), postOff);
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        if (c.getValue() != postCrc) throw new CorruptException("postings CRC mismatch: " + file);
        for (int i = 0; i < gramCount; i++) postingsAt(i);
    }

    /**
     * Ordinals (ascending) of the docs that may contain {@code literal}: every doc whose grams include all literal grams; a superset
     * of the docs that contain it. Returns null when the index cannot be used (literal under 3 bytes: the caller must scan).
     * With {@code asciiIgnoreCase} each gram is the union of its ASCII case variants. Grams are applied rarest first (by
     * directory count) and the loop stops after {@code maxLists} lists or when at most {@link #SMALL_CANDIDATE_SET} remain, which is
     * still a superset. A gram absent from the directory gives an empty result without reading any list.
     */
    public int[] candidates(byte[] literal, boolean asciiIgnoreCase, int maxLists) throws IOException {
        if (literal == null || literal.length < 3) return null;
        int[] qg = GrepGrams.queryGrams(literal, asciiIgnoreCase);
        int[][] groups = new int[qg.length][];
        long[] est = new long[qg.length];
        for (int i = 0; i < qg.length; i++) {
            groups[i] = asciiIgnoreCase ? GrepGrams.variants(qg[i]) : new int[]{qg[i]};
            for (int g : groups[i]) est[i] += count(g);
            if (est[i] == 0) return new int[0];
        }
        Integer[] order = new Integer[qg.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (p, q) -> Long.compare(est[p], est[q]));
        int[] cand = null;
        int used = 0;
        for (int oi : order) {
            List<int[]> ls = new ArrayList<>();
            for (int g : groups[oi]) if (count(g) > 0) ls.add(postings(g));
            int[] l = ls.size() == 1 ? ls.get(0) : union(ls);
            cand = cand == null ? l : intersect(cand, l);
            used++;
            if (cand.length <= SMALL_CANDIDATE_SET || used >= Math.max(1, maxLists)) break;
        }
        return cand;
    }

    /**
     * Ordinals (ascending) of the docs that may satisfy the query tree, a superset of the docs with a match; null when the tree is
     * ANY (the index cannot help). A literal is evaluated as by {@link #candidates(byte[], boolean, int)}; OR is the union of its
     * children; AND intersects its children rarest first (by directory counts) and stops once at most
     * {@link #SMALL_CANDIDATE_SET} docs remain.
     */
    public int[] candidates(GrepQueryTree tree, int maxLists) throws IOException {
        return evalNode(tree.root(), tree.ignoreCase(), maxLists);
    }

    private int[] evalNode(GrepQueryTree.Node n, boolean ic, int maxLists) throws IOException {
        if (n instanceof GrepQueryTree.Lit l) return candidates(l.raw(), ic, maxLists);
        if (n instanceof GrepQueryTree.Or o) {
            List<int[]> ls = new ArrayList<>();
            for (GrepQueryTree.Node k : o.kids()) {
                int[] r = evalNode(k, ic, maxLists);
                if (r == null) return null;
                if (r.length > 0) ls.add(r);
            }
            return ls.isEmpty() ? new int[0] : ls.size() == 1 ? ls.get(0) : union(ls);
        }
        if (n instanceof GrepQueryTree.And a) {
            List<GrepQueryTree.Node> kids = new ArrayList<>(a.kids());
            long[] est = new long[kids.size()];
            for (int i = 0; i < est.length; i++) est[i] = estimate(kids.get(i), ic);
            Integer[] order = new Integer[kids.size()];
            for (int i = 0; i < order.length; i++) order[i] = i;
            Arrays.sort(order, (p, q) -> Long.compare(est[p], est[q]));
            int[] cand = null;
            for (int oi : order) {
                int[] r = evalNode(kids.get(oi), ic, maxLists);
                if (r == null) continue;
                cand = cand == null ? r : intersect(cand, r);
                if (cand.length <= SMALL_CANDIDATE_SET) break;
            }
            return cand;
        }
        return null;
    }

    /** Upper bound of the docs a node can yield, from the directory only: the rarest gram of a literal, the sum for OR, the smallest child for AND. */
    private long estimate(GrepQueryTree.Node n, boolean ic) {
        if (n instanceof GrepQueryTree.Lit l) {
            long best = docCount;
            for (int g : GrepGrams.queryGrams(l.raw(), ic)) {
                long c = 0;
                if (ic) for (int v : GrepGrams.variants(g)) c += count(v);
                else c = count(g);
                best = Math.min(best, c);
            }
            return best;
        }
        if (n instanceof GrepQueryTree.Or o) {
            long s = 0;
            for (GrepQueryTree.Node k : o.kids()) s += estimate(k, ic);
            return Math.min(s, docCount);
        }
        if (n instanceof GrepQueryTree.And a) {
            long m = docCount;
            for (GrepQueryTree.Node k : a.kids()) m = Math.min(m, estimate(k, ic));
            return m;
        }
        return docCount;
    }

    static int[] union(List<int[]> ls) {
        int total = 0;
        for (int[] l : ls) total += l.length;
        int[] all = new int[total];
        int k = 0;
        for (int[] l : ls) { System.arraycopy(l, 0, all, k, l.length); k += l.length; }
        Arrays.sort(all);
        int n = 0;
        for (int i = 0; i < all.length; i++) if (n == 0 || all[n - 1] != all[i]) all[n++] = all[i];
        return Arrays.copyOf(all, n);
    }

    static int[] intersect(int[] x, int[] y) {
        int[] r = new int[Math.min(x.length, y.length)];
        int i = 0, j = 0, n = 0;
        while (i < x.length && j < y.length) {
            if (x[i] < y[j]) i++;
            else if (x[i] > y[j]) j++;
            else { r[n++] = x[i]; i++; j++; }
        }
        return Arrays.copyOf(r, n);
    }

    @Override public void close() throws IOException { ch.close(); }
}
