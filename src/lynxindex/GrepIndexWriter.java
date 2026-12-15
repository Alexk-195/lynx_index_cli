// @file_purpose Writer of the grep trigram index (ticket 3022): buffers docs, flushes immutable path-sorted segments with a gram directory and delta-varint posting lists, windowed reading of large files, k-way segment merge.
// @keywords GrepIndexWriter segment flush merge k-way path order UTF-8 byte order gram directory posting delta varint windows overlap stream threshold grepView bounded memory manifest building complete atomic rename lgti ticket 3022
package lynxindex;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * Builds the segments of one source's grep index (directory {@code <database_name>.grepidx/<project_id>/}). Feed every file with
 * {@link #add} / {@link #addFile}; docs are buffered (as their distinct grams, not their bytes) and a segment sorted by
 * path is flushed when the input bound ({@code maxBytes}, {@code maxDocs} or {@code maxPairs}) is reached, so memory stays
 * bounded. {@link #finish} flushes the rest and marks the manifest {@code complete}; until then it says {@code building}. {@code add} may be
 * called from several threads (extraction runs in the caller's thread). The bytes passed in must come from
 * {@link TextFileReader#grepView}; {@link #addFile} does that itself.
 */
public final class GrepIndexWriter {

    public static final long DEFAULT_MAX_BYTES = 256L << 20;
    public static final int DEFAULT_MAX_DOCS = 50_000;
    /** Buffered (gram, doc) pairs, 4 bytes each: bounds the heap of a flush to about 160 MB of pairs plus the posting buffers. */
    public static final long DEFAULT_MAX_PAIRS = 40_000_000L;

    private record BufDoc(long nodeId, long hash, byte[] path, int[] grams) {}

    private final Path dir;
    private final int projectId;
    private final long maxBytes, maxPairs;
    private final int maxDocs;
    private final GrepIndexFormat.Manifest manifest;
    private final ThreadLocal<GrepGrams.Extractor> extractor = ThreadLocal.withInitial(GrepGrams.Extractor::new);
    private final List<BufDoc> buf = new ArrayList<>();
    private long bufBytes, bufPairs;

    public GrepIndexWriter(Path dir, int projectId) throws IOException {
        this(dir, projectId, DEFAULT_MAX_BYTES, DEFAULT_MAX_DOCS, DEFAULT_MAX_PAIRS);
    }

    /** Opens {@code dir} (created if needed) for appending segments to its manifest and marks it {@code building}; leftovers of a crashed run are removed. */
    public GrepIndexWriter(Path dir, int projectId, long maxBytes, int maxDocs, long maxPairs) throws IOException {
        this(dir, projectId, maxBytes, maxDocs, maxPairs, false);
    }

    /**
     * Opens an existing {@code complete} index for appending delta segments (ticket 3023): the manifest state is not touched, so
     * readers keep using the index while the flush runs. Throws when there is no manifest.
     */
    public static GrepIndexWriter append(Path dir, int projectId) throws IOException {
        if (GrepIndexFormat.Manifest.load(dir) == null) throw new IOException("no grep index to append to: " + dir);
        return new GrepIndexWriter(dir, projectId, DEFAULT_MAX_BYTES, DEFAULT_MAX_DOCS, DEFAULT_MAX_PAIRS, true);
    }

    private GrepIndexWriter(Path dir, int projectId, long maxBytes, int maxDocs, long maxPairs, boolean keepState) throws IOException {
        this.dir = dir;
        this.projectId = projectId;
        this.maxBytes = maxBytes;
        this.maxDocs = maxDocs;
        this.maxPairs = maxPairs;
        Files.createDirectories(dir);
        GrepIndexFormat.Manifest m = GrepIndexFormat.Manifest.load(dir);
        this.manifest = m != null ? m : new GrepIndexFormat.Manifest();
        if (!keepState) manifest.state = GrepIndexFormat.STATE_BUILDING;
        removeOrphans(dir, manifest);
        if (!keepState) manifest.save(dir);
    }

    /** Deletes temp files and segment files that the manifest does not list (an interrupted flush or merge). */
    static void removeOrphans(Path dir, GrepIndexFormat.Manifest m) throws IOException {
        Set<String> keep = new HashSet<>();
        keep.add(GrepIndexFormat.MANIFEST);
        for (String s : m.segments) { keep.add(s); keep.add(GrepIndexFormat.deletionName(s)); }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                if (!keep.contains(n) && (n.endsWith(".tmp") || n.endsWith(".post") || n.endsWith(".lgti") || n.endsWith(".del"))) Files.deleteIfExists(p);
            }
        }
    }

    /** Adds one file given its grep view bytes. {@code hash} is {@code nodes.hash} (or -1), {@code relPath} is relative to the project root. */
    public void add(long nodeId, long hash, String relPath, byte[] grepView) throws IOException {
        addGrams(nodeId, hash, relPath, extractor.get().grams(grepView), grepView.length);
    }

    /**
     * Reads {@code file} and adds it. A file above {@code streamThreshold} bytes without a UTF-16/32 BOM is read in windows of
     * {@code windowBytes} that overlap by two bytes (grams across window edges), like the scanner streams it; any other file
     * is read whole and goes through {@link TextFileReader#grepView}.
     */
    public void addFile(long nodeId, long hash, String relPath, Path file, long streamThreshold, int windowBytes) throws IOException {
        GrepGrams.Extractor ex = extractor.get();
        long size = Files.size(file);
        if (size > streamThreshold) {
            try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
                if (!TextFileReader.hasWideBom(ch)) {
                    int cap = Math.max(windowBytes, 3 + GrepGrams.WINDOW_OVERLAP);
                    byte[] w = new byte[cap];
                    int len = 0;
                    long total = 0;
                    boolean eof = false;
                    while (!eof) {
                        while (len < cap) {
                            int n = ch.read(ByteBuffer.wrap(w, len, cap - len));
                            if (n < 0) { eof = true; break; }
                            len += n;
                        }
                        total += len;
                        if (len >= 3) ex.feed(w, 0, len);
                        if (!eof) {
                            System.arraycopy(w, len - GrepGrams.WINDOW_OVERLAP, w, 0, GrepGrams.WINDOW_OVERLAP);
                            total -= GrepGrams.WINDOW_OVERLAP;
                            len = GrepGrams.WINDOW_OVERLAP;
                        }
                    }
                    addGrams(nodeId, hash, relPath, ex.finish(), total);
                    return;
                }
                byte[] view = TextFileReader.grepView(Channels.newInputStream(ch).readAllBytes());
                addGrams(nodeId, hash, relPath, ex.grams(view), view.length);
                return;
            }
        }
        byte[] view = TextFileReader.grepView(Files.readAllBytes(file));
        addGrams(nodeId, hash, relPath, ex.grams(view), view.length);
    }

    private synchronized void addGrams(long nodeId, long hash, String relPath, int[] grams, long bytes) throws IOException {
        buf.add(new BufDoc(nodeId, hash, relPath.getBytes(StandardCharsets.UTF_8), grams));
        bufBytes += bytes;
        bufPairs += grams.length;
        if (bufBytes >= maxBytes || buf.size() >= maxDocs || bufPairs >= maxPairs) flush();
    }

    /** Number of segments written so far (all runs of this directory). */
    public synchronized int segmentCount() { return manifest.segments.size(); }

    /** Writes the buffered docs as one new segment and lists it in the manifest. No-op when nothing is buffered. */
    public synchronized void flush() throws IOException {
        if (buf.isEmpty()) return;
        buf.sort((a, b) -> Arrays.compareUnsigned(a.path(), b.path()));
        int n = buf.size();
        long[] nodeIds = new long[n], hashes = new long[n];
        byte[][] paths = new byte[n][];
        for (int i = 0; i < n; i++) { BufDoc d = buf.get(i); nodeIds[i] = d.nodeId(); hashes[i] = d.hash(); paths[i] = d.path(); }

        int[] idxOf = new int[GrepGrams.GRAMS];
        Arrays.fill(idxOf, -1);
        int ng = 0;
        int[] gramOf = new int[1 << 16], cnt = new int[1 << 16], last = new int[1 << 16], plen = new int[1 << 16];
        byte[][] post = new byte[1 << 16][];
        for (int ord = 0; ord < n; ord++) {
            for (int g : buf.get(ord).grams()) {
                int id = idxOf[g];
                if (id < 0) {
                    id = ng++;
                    idxOf[g] = id;
                    if (id == gramOf.length) {
                        int c = id * 2;
                        gramOf = Arrays.copyOf(gramOf, c); cnt = Arrays.copyOf(cnt, c); last = Arrays.copyOf(last, c);
                        plen = Arrays.copyOf(plen, c); post = Arrays.copyOf(post, c);
                    }
                    gramOf[id] = g; last[id] = -1; post[id] = new byte[4];
                }
                byte[] l = post[id];
                if (plen[id] + 5 > l.length) { l = Arrays.copyOf(l, l.length * 2); post[id] = l; }
                plen[id] = GrepGrams.putVarint(l, plen[id], ord - last[id]);
                last[id] = ord;
                cnt[id]++;
            }
        }
        idxOf = null;
        long[] keys = new long[ng];
        for (int id = 0; id < ng; id++) keys[id] = ((long) gramOf[id] << 32) | id;
        Arrays.sort(keys);

        int segNo = manifest.nextSegment;
        String name = GrepIndexFormat.segmentName(segNo);
        Path tmp = dir.resolve(name + ".tmp");
        try (SegmentSink sink = new SegmentSink(tmp)) {
            for (long k : keys) {
                int id = (int) k;
                sink.addList(gramOf[id], cnt[id], post[id], plen[id]);
                post[id] = null;
            }
            sink.finish(projectId, nodeIds, hashes, paths);
        }
        GrepIndexFormat.moveAtomic(tmp, dir.resolve(name));
        manifest.nextSegment = segNo + 1;
        manifest.segments.add(name);
        manifest.save(dir);
        buf.clear();
        bufBytes = 0;
        bufPairs = 0;
    }

    /** Flushes the rest and marks the index {@code complete} (a writer from {@link #append} keeps it complete). */
    public synchronized void finish() throws IOException {
        flush();
        if (!GrepIndexFormat.STATE_COMPLETE.equals(manifest.state)) manifest.builtAt = System.currentTimeMillis();
        manifest.state = GrepIndexFormat.STATE_COMPLETE;
        manifest.save(dir);
    }

    // ---------------------------------------------------------------------------------------------
    // Merge
    // ---------------------------------------------------------------------------------------------

    /**
     * Merges the segments (with their deleted ordinals) into one new segment file {@code target}: live docs in path order (ties
     * in segment order), directory rewritten. Memory: doc tables plus one gram's lists at a time.
     */
    static void mergeSegments(List<GrepIndexReader> rs, List<BitSet> deleted, int projectId, Path target) throws IOException {
        record Ref(int seg, int ord) {}
        List<Ref> live = new ArrayList<>();
        for (int s = 0; s < rs.size(); s++) {
            for (int o = 0; o < rs.get(s).docCount(); o++) if (!deleted.get(s).get(o)) live.add(new Ref(s, o));
        }
        live.sort((a, b) -> {
            int c = Arrays.compareUnsigned(rs.get(a.seg()).pathBytes(a.ord()), rs.get(b.seg()).pathBytes(b.ord()));
            return c != 0 ? c : Integer.compare(a.seg(), b.seg());
        });
        int n = live.size();
        int[][] newOrd = new int[rs.size()][];
        for (int s = 0; s < rs.size(); s++) { newOrd[s] = new int[rs.get(s).docCount()]; Arrays.fill(newOrd[s], -1); }
        long[] nodeIds = new long[n], hashes = new long[n];
        byte[][] paths = new byte[n][];
        for (int i = 0; i < n; i++) {
            Ref r = live.get(i);
            newOrd[r.seg()][r.ord()] = i;
            nodeIds[i] = rs.get(r.seg()).nodeId(r.ord());
            hashes[i] = rs.get(r.seg()).hash(r.ord());
            paths[i] = rs.get(r.seg()).pathBytes(r.ord());
        }
        int[] pos = new int[rs.size()];
        try (SegmentSink sink = new SegmentSink(target)) {
            while (true) {
                int min = Integer.MAX_VALUE;
                for (int s = 0; s < rs.size(); s++) if (pos[s] < rs.get(s).gramCount()) min = Math.min(min, rs.get(s).gramAt(pos[s]));
                if (min == Integer.MAX_VALUE) break;
                int total = 0;
                int[][] parts = new int[rs.size()][];
                for (int s = 0; s < rs.size(); s++) {
                    if (pos[s] < rs.get(s).gramCount() && rs.get(s).gramAt(pos[s]) == min) {
                        int[] ords = rs.get(s).postingsAt(pos[s]++);
                        int k = 0;
                        for (int o : ords) { int m = newOrd[s][o]; if (m >= 0) ords[k++] = m; }
                        parts[s] = Arrays.copyOf(ords, k);
                        total += k;
                    }
                }
                if (total == 0) continue;
                int[] all = new int[total];
                int k = 0;
                for (int[] p : parts) if (p != null) { System.arraycopy(p, 0, all, k, p.length); k += p.length; }
                Arrays.sort(all);
                byte[] enc = new byte[total * 5];
                int len = 0, prev = -1;
                for (int o : all) { len = GrepGrams.putVarint(enc, len, o - prev); prev = o; }
                sink.addList(min, total, enc, len);
            }
            sink.finish(projectId, nodeIds, hashes, paths);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Segment file output
    // ---------------------------------------------------------------------------------------------

    /**
     * Writes one segment: the posting lists arrive in gram order and go to a side file (with their CRC) while the directory
     * grows in memory; {@link #finish} then writes header placeholder, directory, doc table and postings, fills in the header and fsyncs.
     */
    static final class SegmentSink implements AutoCloseable {
        private final Path target;
        private final Path postTmp;
        private OutputStream postOut;
        private final CRC32 postCrc = new CRC32();
        private long postLen;
        private int[] grams = new int[1 << 12], counts = new int[1 << 12];
        private long[] offs = new long[1 << 12];
        private int n;

        SegmentSink(Path target) throws IOException {
            this.target = target;
            this.postTmp = target.resolveSibling(target.getFileName() + ".post");
            this.postOut = new BufferedOutputStream(Files.newOutputStream(postTmp), 1 << 20);
        }

        void addList(int gram, int count, byte[] bytes, int len) throws IOException {
            if (n == grams.length) {
                grams = Arrays.copyOf(grams, n * 2); counts = Arrays.copyOf(counts, n * 2); offs = Arrays.copyOf(offs, n * 2);
            }
            grams[n] = gram; counts[n] = count; offs[n] = postLen; n++;
            postOut.write(bytes, 0, len);
            postCrc.update(bytes, 0, len);
            postLen += len;
        }

        void finish(int projectId, long[] nodeIds, long[] hashes, byte[][] paths) throws IOException {
            postOut.close();
            postOut = null;
            int docs = nodeIds.length;
            CRC32 dirCrc = new CRC32(), docCrc = new CRC32();
            long dirLen = (long) n * GrepIndexFormat.DIR_ENTRY;
            long docLen = 0;
            for (byte[] p : paths) docLen += 20 + p.length;
            try (FileChannel ch = FileChannel.open(target, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE, StandardOpenOption.READ)) {
                ch.position(GrepIndexFormat.HEADER_SIZE);
                OutputStream out = new BufferedOutputStream(Channels.newOutputStream(ch), 1 << 20);
                ByteBuffer e = GrepIndexFormat.le(GrepIndexFormat.DIR_ENTRY);
                for (int i = 0; i < n; i++) {
                    e.clear();
                    e.putInt(grams[i]).putInt(counts[i]).putLong(offs[i]);
                    out.write(e.array());
                    dirCrc.update(e.array());
                }
                ByteBuffer d = GrepIndexFormat.le(20);
                for (int i = 0; i < docs; i++) {
                    d.clear();
                    d.putLong(nodeIds[i]).putLong(hashes[i]).putInt(paths[i].length);
                    out.write(d.array());
                    out.write(paths[i]);
                    docCrc.update(d.array());
                    docCrc.update(paths[i]);
                }
                try (InputStream in = Files.newInputStream(postTmp)) { in.transferTo(out); }
                out.flush();
                long fileLen = GrepIndexFormat.HEADER_SIZE + dirLen + docLen + postLen;
                if (ch.position() != fileLen) throw new IOException("segment size accounting error");
                ByteBuffer h = GrepIndexFormat.le(GrepIndexFormat.HEADER_SIZE);
                h.putInt(GrepIndexFormat.MAGIC).putInt(GrepIndexFormat.FORMAT_VERSION).putInt(projectId).putInt(docs).putInt(n).putInt(0);
                h.putLong(GrepIndexFormat.HEADER_SIZE).putLong(GrepIndexFormat.HEADER_SIZE + dirLen).putLong(docLen);
                h.putLong(GrepIndexFormat.HEADER_SIZE + dirLen + docLen).putLong(postLen).putLong(fileLen);
                h.putInt((int) dirCrc.getValue()).putInt((int) docCrc.getValue()).putInt((int) postCrc.getValue());
                h.putInt(124, (int) GrepIndexFormat.crc(h.array(), 0, 124));
                h.clear();
                while (h.hasRemaining()) ch.write(h, h.position());
                ch.force(true);
            }
            Files.deleteIfExists(postTmp);
        }

        @Override public void close() throws IOException {
            if (postOut != null) { postOut.close(); postOut = null; }
            Files.deleteIfExists(postTmp);
        }
    }
}
