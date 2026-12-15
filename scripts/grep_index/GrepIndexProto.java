// @file_purpose Ticket 3020 prototype: exact trigram candidate index for grep (raw-byte 3-grams per file, delta-varint posting lists, own file or SQLite blob store) plus a bench that verifies results against the real GrepScanner.
// @keywords GrepIndexProto trigram posting list delta varint candidate files intersect ignore case variants gram bitmap bloom false positive sqlite blob postings bench p50 p95 cold warm fadvise result identity ticket 3020
package lynxindex;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Prototype of an exact grep candidate index (ticket 3020). Not production code: it lives in package
 * {@code lynxindex} only to reuse the real {@link GrepScanner} as the verifier and the package-private
 * pre-filter fields of {@link GrepQuery}.
 *
 * <p>Index: for every file the set of distinct 3-byte grams of exactly the bytes the scanner searches
 * (raw bytes, or the UTF-8 view of a UTF-16/32 BOM file). Case, punctuation and symbols are kept. A
 * query uses the bytes the scanner itself uses to reject files ({@code needle} for case-sensitive
 * {@code --fixed}, {@code preBytes} otherwise); a file can only match if it contains every gram of
 * those bytes, so the candidate set is a superset of the files the scanner would not reject, and the
 * scanner then decides every row on the real bytes. With {@code --ignore_case} each gram is the union
 * of its ASCII case variants (the scanner folds ASCII only). No usable literal (under 3 bytes, regex
 * without a required literal) = full scan, the unchanged path.
 *
 * <p>Usage (classpath: the lynx build dir plus sqlite-jdbc; see scripts/grep_index/run_bench.sh):
 * <pre>
 *   build --db DB --out DIR [--threads N] [--bitmap 4096] [--sqlite true]
 *   bench --db DB --out DIR --patterns FILE [--reps N] [--cold true] [--evict CMD] [--store file|sqlite] [--tsv OUT]
 * </pre>
 */
public final class GrepIndexProto {

    private static final int GRAMS = 1 << 24;

    public static void main(String[] args) throws Exception {
        Map<String, String> a = new HashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) a.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        switch (args[0]) {
            case "build" -> build(a);
            case "bench" -> bench(a);
            default -> throw new IllegalArgumentException("build | bench");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Listing (identical to grep: NodeItemIterator, projects ordered by name)
    // ---------------------------------------------------------------------------------------------

    static Connection open(String db) throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:file:" + db + "?mode=ro");
    }

    static List<Projects.Entry> targets(Connection c, String sources) throws Exception {
        Projects projects = new Projects(c);
        List<String> req = new ArrayList<>();
        if (sources != null && !sources.isBlank()) for (String s : sources.split(",")) req.add(s.trim());
        return NodeItemIterator.resolveTargets(projects, req, null);
    }

    /** Same targets and order as {@link #targets} without the chunk counts of listAllWithCounts (proposed grep fix). */
    static List<Projects.Entry> fastTargets(Connection c, String sources) throws Exception {
        if (sources != null && !sources.isBlank()) return targets(c, sources);
        return new Projects(c).listAll();
    }

    static List<GrepScanner.Item> list(Connection c, Projects.Entry p) throws Exception {
        List<GrepScanner.Item> out = new ArrayList<>();
        try (NodeItemIterator it = new NodeItemIterator(new Nodes(c), List.of(p), null)) {
            while (it.hasNext()) out.add(it.next());
        }
        return out;
    }

    /** The bytes grep searches for this file: the UTF-8 view of a UTF-16/32 BOM file, else the raw bytes. */
    static byte[] grepView(Path p) throws IOException {
        return TextFileReader.hasWideBom(p) ? TextFileReader.readUtf8(p) : Files.readAllBytes(p);
    }

    // ---------------------------------------------------------------------------------------------
    // Build
    // ---------------------------------------------------------------------------------------------

    /** Per-thread gram extractor: distinct grams of one buffer, via a 2^24-bit seen set. */
    static final class Extractor {
        final long[] seen = new long[GRAMS / 64];
        int[] out = new int[1 << 16];

        int[] grams(byte[] d) {
            int n = 0;
            for (int i = 0; i + 2 < d.length; i++) {
                int g = ((d[i] & 0xff) << 16) | ((d[i + 1] & 0xff) << 8) | (d[i + 2] & 0xff);
                long bit = 1L << g;
                int w = g >>> 6;
                if ((seen[w] & bit) == 0) {
                    seen[w] |= bit;
                    if (n == out.length) out = Arrays.copyOf(out, out.length * 2);
                    out[n++] = g;
                }
            }
            int[] r = Arrays.copyOf(out, n);
            for (int k = 0; k < n; k++) seen[r[k] >>> 6] = 0;
            return r;
        }
    }

    static final class FileGrams {
        int[] grams;       // null = unreadable (not indexed; production would scan it always)
        long bytes;
    }

    static void build(Map<String, String> a) throws Exception {
        Path out = Path.of(a.get("out"));
        Files.createDirectories(out);
        int threads = Integer.parseInt(a.getOrDefault("threads", "8"));
        int bmBits = Integer.parseInt(a.getOrDefault("bitmap", "0"));
        boolean sqlite = Boolean.parseBoolean(a.getOrDefault("sqlite", "false"));
        PrintStream log = System.out;
        try (Connection c = open(a.get("db"))) {
            for (Projects.Entry p : targets(c, a.get("source"))) {
                long t0 = System.nanoTime();
                List<GrepScanner.Item> items = list(c, p);
                long tList = System.nanoTime() - t0;
                byte[][] lists = new byte[GRAMS][];
                int[] lens = new int[GRAMS];
                int[] counts = new int[GRAMS];
                int[] last = new int[GRAMS];
                Arrays.fill(last, -1);
                long pairs = 0, bytes = 0, unreadable = 0;
                long[][] bitmaps = bmBits > 0 ? new long[items.size()][] : null;
                ExecutorService pool = Executors.newFixedThreadPool(threads);
                ThreadLocal<Extractor> ex = ThreadLocal.withInitial(Extractor::new);
                int batch = 2048;
                for (int b0 = 0; b0 < items.size(); b0 += batch) {
                    List<Future<FileGrams>> fs = new ArrayList<>();
                    for (int i = b0; i < Math.min(items.size(), b0 + batch); i++) {
                        Path dp = items.get(i).diskPath();
                        fs.add(pool.submit(() -> {
                            FileGrams fg = new FileGrams();
                            try {
                                byte[] d = grepView(dp);
                                fg.bytes = d.length;
                                fg.grams = ex.get().grams(d);
                            } catch (IOException e) {
                                fg.grams = null;
                            }
                            return fg;
                        }));
                    }
                    for (int k = 0; k < fs.size(); k++) {
                        int ord = b0 + k;
                        FileGrams fg = fs.get(k).get();
                        if (fg.grams == null) { unreadable++; continue; }
                        bytes += fg.bytes;
                        pairs += fg.grams.length;
                        if (bitmaps != null) bitmaps[ord] = bitmap(fg.grams, bmBits);
                        for (int g : fg.grams) {
                            int delta = ord - last[g];
                            last[g] = ord;
                            counts[g]++;
                            byte[] l = lists[g];
                            if (l == null) { l = new byte[4]; lists[g] = l; }
                            if (lens[g] + 5 > l.length) { l = Arrays.copyOf(l, l.length * 2); lists[g] = l; }
                            lens[g] = putVarint(l, lens[g], delta);
                        }
                    }
                }
                pool.shutdown();
                long tGrams = System.nanoTime() - t0 - tList;
                // write the index file
                long w0 = System.nanoTime();
                int nGrams = 0;
                long postBytes = 0;
                for (int g = 0; g < GRAMS; g++) if (lists[g] != null) { nGrams++; postBytes += lens[g]; }
                Path f = out.resolve(p.name() + ".tgi");
                try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(f), 1 << 20))) {
                    o.writeInt(0x54474931);
                    o.writeInt(items.size());
                    o.writeInt(nGrams);
                    long off = 0;
                    for (int g = 0; g < GRAMS; g++) if (lists[g] != null) {
                        o.writeInt(g); o.writeInt(counts[g]); o.writeLong(off); off += lens[g];
                    }
                    for (int g = 0; g < GRAMS; g++) if (lists[g] != null) o.write(lists[g], 0, lens[g]);
                }
                Files.write(out.resolve(p.name() + ".paths"),
                    String.join("\n", items.stream().map(GrepScanner.Item::nodePath).toList()).getBytes(StandardCharsets.UTF_8));
                if (bitmaps != null) {
                    try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(
                            Files.newOutputStream(out.resolve(p.name() + ".bm" + bmBits)), 1 << 20))) {
                        for (long[] bm : bitmaps) for (int w = 0; w < bmBits / 64; w++) o.writeLong(bm == null ? -1L : bm[w]);
                    }
                }
                long tWrite = System.nanoTime() - w0;
                long sq0 = System.nanoTime();
                long sqliteSize = 0;
                if (sqlite) {
                    Path sf = out.resolve(p.name() + ".post.db");
                    Files.deleteIfExists(sf);
                    try (Connection s = DriverManager.getConnection("jdbc:sqlite:" + sf)) {
                        try (Statement st = s.createStatement()) {
                            st.execute("PRAGMA journal_mode=OFF");
                            st.execute("PRAGMA synchronous=OFF");
                            st.execute("CREATE TABLE grep_postings (gram INTEGER PRIMARY KEY, file_count INTEGER NOT NULL, ids BLOB NOT NULL)");
                        }
                        s.setAutoCommit(false);
                        try (PreparedStatement ps = s.prepareStatement("INSERT INTO grep_postings VALUES (?,?,?)")) {
                            for (int g = 0; g < GRAMS; g++) if (lists[g] != null) {
                                ps.setInt(1, g); ps.setInt(2, counts[g]); ps.setBytes(3, Arrays.copyOf(lists[g], lens[g]));
                                ps.executeUpdate();
                            }
                        }
                        s.commit();
                    }
                    sqliteSize = Files.size(sf);
                }
                long tSqlite = System.nanoTime() - sq0;
                log.printf(Locale.ROOT, "build\t%s\tfiles=%d\tunreadable=%d\tbytes=%d\tpairs=%d\tgrams=%d\tpostings_bytes=%d\tindex_file_bytes=%d\tsqlite_bytes=%d"
                        + "\tlist_s=%.2f\tgrams_s=%.2f\twrite_s=%.2f\tsqlite_s=%.2f\tpairs_per_byte=%.3f\tindex_share=%.3f%n",
                    p.name(), items.size(), unreadable, bytes, pairs, nGrams, postBytes, Files.size(f), sqliteSize,
                    tList / 1e9, tGrams / 1e9, tWrite / 1e9, tSqlite / 1e9, pairs / (double) Math.max(1, bytes),
                    Files.size(f) / (double) Math.max(1, bytes));
            }
        }
    }

    static long[] bitmap(int[] grams, int bits) {
        long[] bm = new long[bits / 64];
        for (int g : grams) { int h = mixHash(g) & (bits - 1); bm[h >>> 6] |= 1L << h; }
        return bm;
    }

    static int mixHash(int g) {
        int h = g * 0x9E3779B1;
        return h ^ (h >>> 15);
    }

    static int putVarint(byte[] b, int pos, int v) {
        while ((v & ~0x7f) != 0) { b[pos++] = (byte) ((v & 0x7f) | 0x80); v >>>= 7; }
        b[pos++] = (byte) v;
        return pos;
    }

    // ---------------------------------------------------------------------------------------------
    // Query side
    // ---------------------------------------------------------------------------------------------

    /** One project's index: gram table on the heap, posting bytes memory-mapped (or in SQLite). */
    static final class ProjIndex {
        Projects.Entry project;
        int nFiles;
        int[] grams, counts;
        long[] offs;
        MappedByteBuffer post;
        long postBase;
        String[] paths;
        Connection sqlite;
        PreparedStatement sqliteGet;
        long[][] bitmaps;
        int bmBits;

        static ProjIndex load(Path dir, Projects.Entry p, String store, int bmBits) throws Exception {
            ProjIndex x = new ProjIndex();
            x.project = p;
            Path f = dir.resolve(p.name() + ".tgi");
            try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(f), 1 << 20))) {
                if (in.readInt() != 0x54474931) throw new IOException("bad magic");
                x.nFiles = in.readInt();
                int n = in.readInt();
                x.grams = new int[n]; x.counts = new int[n]; x.offs = new long[n + 1];
                for (int i = 0; i < n; i++) { x.grams[i] = in.readInt(); x.counts[i] = in.readInt(); x.offs[i] = in.readLong(); }
                x.postBase = 12L + 16L * n;
                x.offs[n] = Files.size(f) - x.postBase;
            }
            try (FileChannel ch = FileChannel.open(f, StandardOpenOption.READ)) {
                x.post = ch.map(FileChannel.MapMode.READ_ONLY, x.postBase, ch.size() - x.postBase);
            }
            x.paths = new String(Files.readAllBytes(dir.resolve(p.name() + ".paths")), StandardCharsets.UTF_8).split("\n", -1);
            if ("sqlite".equals(store)) {
                x.sqlite = DriverManager.getConnection("jdbc:sqlite:file:" + dir.resolve(p.name() + ".post.db") + "?mode=ro");
                x.sqliteGet = x.sqlite.prepareStatement("SELECT ids FROM grep_postings WHERE gram = ?");
            }
            if (bmBits > 0) {
                x.bmBits = bmBits;
                x.bitmaps = new long[x.nFiles][bmBits / 64];
                try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(
                        Files.newInputStream(dir.resolve(p.name() + ".bm" + bmBits)), 1 << 20))) {
                    for (long[] bm : x.bitmaps) for (int w = 0; w < bm.length; w++) bm[w] = in.readLong();
                }
            }
            return x;
        }

        int find(int g) { return Arrays.binarySearch(grams, g); }

        int count(int g) { int i = find(g); return i < 0 ? 0 : counts[i]; }

        int[] decode(int g) throws Exception {
            int i = find(g);
            if (i < 0) return new int[0];
            int[] r = new int[counts[i]];
            if (sqliteGet != null) {
                sqliteGet.setInt(1, g);
                byte[] b;
                try (ResultSet rs = sqliteGet.executeQuery()) { rs.next(); b = rs.getBytes(1); }
                int pos = 0, cur = -1;
                for (int k = 0; k < r.length; k++) {
                    int v = 0, sh = 0, bb;
                    do { bb = b[pos++]; v |= (bb & 0x7f) << sh; sh += 7; } while ((bb & 0x80) != 0);
                    cur += v; r[k] = cur;
                }
                return r;
            }
            long pos = offs[i];
            int cur = -1;
            for (int k = 0; k < r.length; k++) {
                int v = 0, sh = 0, bb;
                do { bb = post.get((int) pos++); v |= (bb & 0x7f) << sh; sh += 7; } while ((bb & 0x80) != 0);
                cur += v; r[k] = cur;
            }
            return r;
        }
    }

    /** Distinct grams of the query bytes. */
    static int[] queryGrams(byte[] lit) {
        java.util.TreeSet<Integer> s = new java.util.TreeSet<>();
        for (int i = 0; i + 2 < lit.length; i++)
            s.add(((lit[i] & 0xff) << 16) | ((lit[i + 1] & 0xff) << 8) | (lit[i + 2] & 0xff));
        return s.stream().mapToInt(Integer::intValue).toArray();
    }

    /** ASCII case variants of a gram whose bytes are already lower case (the scanner folds ASCII only). */
    static int[] variants(int g) {
        int[] bs = {(g >>> 16) & 0xff, (g >>> 8) & 0xff, g & 0xff};
        List<Integer> out = new ArrayList<>();
        out.add(0);
        for (int b : bs) {
            List<Integer> next = new ArrayList<>();
            for (int pre : out) {
                next.add((pre << 8) | b);
                if (b >= 'a' && b <= 'z') next.add((pre << 8) | (b - 32));
            }
            out = next;
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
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

    /** Candidate ordinals (sorted) of one project for the literal; grams are applied rarest first. */
    static int[] candidates(ProjIndex x, byte[] lit, boolean ignoreCase, int[] gramsUsed) throws Exception {
        int[] qg = queryGrams(lit);
        int[][] groups = new int[qg.length][];
        long[] est = new long[qg.length];
        for (int i = 0; i < qg.length; i++) {
            groups[i] = ignoreCase ? variants(qg[i]) : new int[]{qg[i]};
            for (int g : groups[i]) est[i] += x.count(g);
        }
        Integer[] order = new Integer[qg.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        Arrays.sort(order, (p, q) -> Long.compare(est[p], est[q]));
        int[] cand = null;
        int used = 0;
        for (int oi : order) {
            if (est[oi] == 0) { gramsUsed[0] = used + 1; return new int[0]; }
            List<int[]> ls = new ArrayList<>();
            for (int g : groups[oi]) if (x.count(g) > 0) ls.add(x.decode(g));
            int[] l = ls.size() == 1 ? ls.get(0) : union(ls);
            cand = cand == null ? l : intersect(cand, l);
            used++;
            if (cand.length <= 16) break; // verifying a handful of files is cheaper than decoding more lists
        }
        gramsUsed[0] = used;
        return cand;
    }

    /** Bitmap pre-filter candidates (all files whose bitmap has every query-gram bit) for comparison. */
    static int bitmapCandidates(ProjIndex x, byte[] lit, boolean ignoreCase) {
        if (x.bitmaps == null) return -1;
        int[] qg = queryGrams(lit);
        int n = 0;
        outer:
        for (long[] bm : x.bitmaps) {
            for (int g : qg) {
                boolean any = false;
                for (int v : ignoreCase ? variants(g) : new int[]{g}) {
                    int h = mixHash(v) & (x.bmBits - 1);
                    if ((bm[h >>> 6] & (1L << h)) != 0) { any = true; break; }
                }
                if (!any) continue outer;
            }
            n++;
        }
        return n;
    }

    // ---------------------------------------------------------------------------------------------
    // Bench
    // ---------------------------------------------------------------------------------------------

    record Pat(String id, String pattern, boolean fixed, boolean ic, String source, String ext, boolean count, int limit) {}

    static List<Pat> patterns(Path f) throws IOException {
        List<Pat> out = new ArrayList<>();
        for (String line : Files.readAllLines(f)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] t = line.split("\t", -1);
            String flags = t[1];
            String pat = t[2].replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
            boolean fixed = false, ic = false, count = false;
            String src = null, ext = null;
            int limit = 50;
            for (String fl : flags.split(",")) {
                if (fl.equals("fixed")) fixed = true;
                else if (fl.equals("ic")) ic = true;
                else if (fl.equals("count")) count = true;
                else if (fl.startsWith("source=")) src = fl.substring(7).replace('+', ',');
                else if (fl.startsWith("ext=")) ext = fl.substring(4);
                else if (fl.startsWith("limit=")) limit = Integer.parseInt(fl.substring(6));
            }
            out.add(new Pat(t[0], pat, fixed, ic, src, ext, count, limit));
        }
        return out;
    }

    record Run(GrepScanner.Result res, long nanos, String mode, long candidates, int gramsUsed, long indexNanos) {}

    static Run baseline(Connection c, Pat p, GrepQuery q, int threads) throws Exception {
        long t0 = System.nanoTime();
        List<Projects.Entry> tg = targets(c, p.source());
        GrepScanner.Options o = new GrepScanner.Options(false, p.count(), p.limit());
        GrepScanner.Result r;
        try (NodeItemIterator it = new NodeItemIterator(new Nodes(c), tg, p.ext())) {
            r = GrepScanner.scan(q, o, it, threads, null, 1 << 30, () -> it.listed);
            if (it.failure != null) throw it.failure;
        }
        return new Run(r, System.nanoTime() - t0, "scan", -1, 0, 0);
    }

    static Run indexed(Connection c, Map<String, ProjIndex> idx, Pat p, GrepQuery q, int threads) throws Exception {
        byte[] lit = q.needle != null ? q.needle : q.preBytes;
        boolean ic = q.needle == null && q.ignoreCase;
        if (lit == null || lit.length < 3) {
            Run b = baseline(c, p, q, threads);
            return new Run(b.res(), b.nanos(), "fallback", -1, 0, 0);
        }
        long t0 = System.nanoTime();
        List<Projects.Entry> tg = fastTargets(c, p.source());
        String extFilter = p.ext() == null ? null : SearchFilters.normalizeExt(p.ext().trim()).toLowerCase(Locale.ROOT);
        List<GrepScanner.Item> items = new ArrayList<>();
        int used = 0;
        for (Projects.Entry e : tg) {
            ProjIndex x = idx.get(e.name());
            int[] gu = {0};
            for (int ord : candidates(x, lit, ic, gu)) {
                String path = x.paths[ord];
                if (extFilter != null && !extFilter.equals(NodeItemIterator.fileExt(path))) continue;
                items.add(new GrepScanner.Item(path, NodeItemIterator.resolveDiskPath(e, path)));
            }
            used = Math.max(used, gu[0]);
        }
        long tIdx = System.nanoTime() - t0;
        GrepScanner.Options o = new GrepScanner.Options(false, p.count(), p.limit());
        Iterator<GrepScanner.Item> it = items.iterator();
        GrepScanner.Result r = GrepScanner.scan(q, o, it, threads, null, 1 << 30, () -> items.size());
        return new Run(r, System.nanoTime() - t0, "index", items.size(), used, tIdx);
    }

    static String diff(GrepScanner.Result a, GrepScanner.Result b) {
        if (!a.matches().equals(b.matches())) return "matches differ (" + a.matches().size() + " vs " + b.matches().size() + ")";
        if (!a.perSource().equals(b.perSource())) return "perSource differ " + a.perSource() + " vs " + b.perSource();
        if (a.totalLines() != b.totalLines()) return "totalLines " + a.totalLines() + " vs " + b.totalLines();
        if (a.truncated() != b.truncated()) return "truncated differ";
        if (a.profile().filesWithHits != b.profile().filesWithHits) return "filesWithHits " + a.profile().filesWithHits + " vs " + b.profile().filesWithHits;
        if (a.profile().filesSkippedNonUtf8 != b.profile().filesSkippedNonUtf8) return "skippedNonUtf8 differ";
        return null;
    }

    static double pct(long[] v, double q) {
        long[] s = v.clone();
        Arrays.sort(s);
        int i = (int) Math.ceil(q * s.length) - 1;
        return s[Math.max(0, Math.min(s.length - 1, i))] / 1e6;
    }

    static void evict(String cmd) throws Exception {
        if (cmd == null) return;
        Process pr = new ProcessBuilder("bash", "-c", cmd).inheritIO().start();
        if (pr.waitFor() != 0) throw new IOException("evict failed: " + cmd);
    }

    static void bench(Map<String, String> a) throws Exception {
        Path dir = Path.of(a.get("out"));
        int reps = Integer.parseInt(a.getOrDefault("reps", "5"));
        boolean cold = Boolean.parseBoolean(a.getOrDefault("cold", "false"));
        String evictCmd = a.get("evict");
        String store = a.getOrDefault("store", "file");
        int bm = Integer.parseInt(a.getOrDefault("bitmap", "0"));
        int threads = Integer.parseInt(a.getOrDefault("threads", "8"));
        boolean skipBase = Boolean.parseBoolean(a.getOrDefault("skip_baseline", "false"));
        PrintStream out = a.containsKey("tsv") ? new PrintStream(Files.newOutputStream(Path.of(a.get("tsv"))), true) : System.out;
        try (Connection c = open(a.get("db"))) {
            long l0 = System.nanoTime();
            Map<String, ProjIndex> idx = new HashMap<>();
            for (Projects.Entry e : targets(c, null)) idx.put(e.name(), ProjIndex.load(dir, e, store, bm));
            System.err.printf(Locale.ROOT, "index load %.2f s%n", (System.nanoTime() - l0) / 1e9);
            out.println("id\tmode\tidentical\tmatches\ttotal_lines\tfiles_hit\tfiles_scanned_base\tcandidates\tbitmap_cand\tgrams_used"
                + "\tbase_p50_ms\tbase_p95_ms\tidx_p50_ms\tidx_p95_ms\tidx_lookup_p50_ms\tspeedup_p50\tbase_MB_read\tidx_files_opened\tidx_MB_read");
            for (Pat p : patterns(Path.of(a.get("patterns")))) {
                GrepQuery q = GrepScanner.compile(p.pattern(), p.fixed(), p.ic());
                long[] bt = new long[reps], it = new long[reps], lt = new long[reps];
                Run lastB = null, lastI = null;
                String bad = null;
                for (int r = 0; r < reps; r++) {
                    if (!skipBase) {
                        if (cold) evict(evictCmd);
                        lastB = baseline(c, p, q, threads);
                        bt[r] = lastB.nanos();
                    }
                    if (cold) evict(evictCmd);
                    lastI = indexed(c, idx, p, q, threads);
                    it[r] = lastI.nanos();
                    lt[r] = lastI.indexNanos();
                    if (lastB != null && bad == null) bad = diff(lastB.res(), lastI.res());
                }
                byte[] lit = q.needle != null ? q.needle : q.preBytes;
                int bmc = -1;
                if (bm > 0 && lit != null && lit.length >= 3) {
                    bmc = 0;
                    for (Projects.Entry e : targets(c, p.source())) bmc += bitmapCandidates(idx.get(e.name()), lit, q.needle == null && q.ignoreCase);
                }
                GrepScanner.Result rr = lastI.res();
                out.printf(Locale.ROOT, "%s\t%s\t%s\t%d\t%d\t%d\t%s\t%d\t%d\t%d\t%s\t%s\t%.1f\t%.1f\t%.2f\t%s\t%s\t%d\t%.1f%n",
                    p.id(), lastI.mode(), skipBase ? "n/a" : (bad == null ? "yes" : "NO: " + bad),
                    rr.matches().size(), rr.totalLines(), rr.profile().filesWithHits,
                    lastB == null ? "-" : String.valueOf(lastB.res().profile().filesOpened),
                    lastI.candidates(), bmc, lastI.gramsUsed(),
                    skipBase ? "-" : String.format(Locale.ROOT, "%.1f", pct(bt, 0.5)),
                    skipBase ? "-" : String.format(Locale.ROOT, "%.1f", pct(bt, 0.95)),
                    pct(it, 0.5), pct(it, 0.95), pct(lt, 0.5),
                    skipBase ? "-" : String.format(Locale.ROOT, "%.1f", pct(bt, 0.5) / Math.max(0.01, pct(it, 0.5))),
                    lastB == null ? "-" : String.format(Locale.ROOT, "%.1f", lastB.res().profile().bytesRead / 1048576.0),
                    rr.profile().filesOpened, rr.profile().bytesRead / 1048576.0);
            }
        }
    }
}
