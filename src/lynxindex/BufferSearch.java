// @file_purpose Whole-buffer byte-literal search kernel of grep (--fixed, case-sensitive): no line parsing, line numbers only for hits, windowed streaming for huge files, strict UTF-8 check.
// @keywords BufferSearch byte-exact needle ISO_8859_1 String.indexOf whole file buffer overlapping window multi-line needle one row per matching line lenient UTF-8 decode long line display window validUtf8 streaming windows ticket 1880 1890 single open BOM from buffer ticket 3021
package lynxindex;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds an exact byte string in the raw content of a file without splitting it into lines; the fast
 * path of {@link GrepScanner} for {@code --fixed} without {@code --ignore_case} (ticket 1880, merged
 * into grep by ticket 1890).
 *
 * <p>The file is read as one {@code byte[]} (files above {@link GrepScanner.Options#streamThreshold}
 * are streamed in overlapping windows), viewed as an ISO-8859-1 {@link String} (a single memcpy,
 * because compact strings store Latin-1 as bytes) and searched with the vectorised
 * {@code String.indexOf}; this beat a hand-written first-byte loop, Horspool and memory mapping
 * (ticket 1880). Line numbers are counted incrementally only up to each hit, line text is decoded only
 * for hits. Lines end at {@code \n} only, a {@code \r} directly before it is dropped from the text.
 * One row per matching line, located at the line of the first byte of the match.
 */
final class BufferSearch {

    private BufferSearch() {}

    /** Mutable per-file search state, shared by whole-buffer and windowed passes. */
    private static final class State {
        final GrepQuery q;
        final GrepScanner.Options o;
        final String nodePath;
        final List<GrepScanner.Match> out = new ArrayList<>();
        long hitLines;
        long countedUpTo;   // absolute offset: newlines in [0, countedUpTo) are in lineNo
        int lineNo = 1;
        long nextFrom;      // absolute offset: hits starting before this are on an already reported line
        long lineSampleNs;
        int sampled;

        State(GrepQuery q, GrepScanner.Options o, String nodePath) {
            this.q = q;
            this.o = o;
            this.nodePath = nodePath;
        }

        boolean full() {
            return !o.countOnly && out.size() >= o.limit;
        }
    }

    private static final int SAMPLE_HITS = 16;

    /**
     * Searches one regular file. Fills the match list, hit-line count, binary / invalid-UTF-8 flags and
     * the timers of {@code fo}; {@code t0} is the start of the file's processing (for the read timer).
     */
    static void scanFile(GrepQuery q, GrepScanner.Options o, GrepScanner.Item item, GrepScanner.FileOut fo,
                         long t0) throws IOException {
        Path path = item.diskPath();
        State st = new State(q, o, item.nodePath());
        long tSearch = 0;
        // Ticket 2950: a UTF-16/32 file is searched through its UTF-8 view (never streamed; bounded by max_file_kb).
        // Ticket 3021: the file is opened once; the BOM is read from the head of the buffer (or of the open channel).
        byte[] data = null;
        if (fo.size > o.streamThreshold) {
            try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
                if (TextFileReader.hasWideBom(ch)) {
                    data = TextFileReader.grepView(Channels.newInputStream(ch).readAllBytes());
                } else {
                    fo.streamed = true;
                    tSearch = scanStreaming(st, ch, fo, t0);
                }
            }
        } else {
            data = Files.readAllBytes(path);
            data = TextFileReader.grepView(data);
        }
        if (data != null) {
            long t1 = System.nanoTime();
            fo.readNs = t1 - t0;
            fo.binary = GrepScanner.hasNulInHead(data, data.length);
            if (data.length >= q.needle.length) {
                searchWindow(st, data, data.length, 0, data.length - q.needle.length + 1, true);
            }
            tSearch = System.nanoTime() - t1;
            if (st.hitLines > 0) {
                long u0 = System.nanoTime();
                fo.invalidUtf8 = !validUtf8(data, data.length);
                fo.utf8Ns = System.nanoTime() - u0;
            }
            fo.size = data.length;
        }
        if (st.hitLines > 0 && fo.streamed) {
            long u0 = System.nanoTime();
            fo.invalidUtf8 = !validUtf8(path);
            fo.utf8Ns = System.nanoTime() - u0;
        }
        long lookup = st.sampled == 0 ? 0 : st.lineSampleNs * st.hitLines / st.sampled;
        lookup = Math.min(lookup, tSearch);
        fo.lineNs = lookup;
        fo.searchNs = tSearch - lookup;
        fo.hitLines = st.hitLines;
        fo.matches = st.out;
    }

    /**
     * Reports the matching lines whose match starts in {@code [base+from, base+acceptBefore)}; {@code buf[0, len)}
     * holds the file bytes starting at absolute offset {@code base}.
     */
    private static void searchWindow(State st, byte[] buf, int len, long base, int acceptBefore, boolean eof) {
        String hay = new String(buf, 0, len, StandardCharsets.ISO_8859_1);
        String needle = st.q.needleLatin1;
        int from = (int) Math.max(0, st.nextFrom - base);
        while (from < acceptBefore && !st.full()) {
            int p = hay.indexOf(needle, from);
            if (p < 0 || p >= acceptBefore) break;
            boolean timed = st.sampled < SAMPLE_HITS;
            long t0 = timed ? System.nanoTime() : 0;
            // line number: newlines in [countedUpTo, p)
            int k = (int) (st.countedUpTo - base);
            while (true) {
                int nl = hay.indexOf('\n', k);
                if (nl < 0 || nl >= p) break;
                st.lineNo++;
                k = nl + 1;
            }
            st.countedUpTo = base + p;
            int e = hay.indexOf('\n', p);
            boolean lineOpen = e < 0;           // no terminator in this buffer
            if (lineOpen) e = len;
            st.hitLines++;
            if (!st.o.countOnly) {
                int ls = p == 0 ? 0 : hay.lastIndexOf('\n', p - 1) + 1;
                st.out.add(new GrepScanner.Match(st.nodePath, st.lineNo, lineText(buf, ls, e, p)));
            }
            st.nextFrom = base + e + (lineOpen && !eof ? 0 : 1);
            from = e + 1;
            if (timed) {
                st.lineSampleNs += System.nanoTime() - t0;
                st.sampled++;
            }
        }
    }

    /** Lenient decode of the line {@code [ls, e)}; very long lines are cut to a window around the hit at {@code p}. */
    private static String lineText(byte[] buf, int ls, int e, int p) {
        if (e > ls && buf[e - 1] == '\r') e--;
        if (e - ls <= GrepScanner.LONG_LINE) return new String(buf, ls, e - ls, StandardCharsets.UTF_8);
        int s0 = Math.max(ls, p - GrepScanner.MAX_SHOWN / 2);
        int s1 = Math.min(e, s0 + GrepScanner.MAX_SHOWN);
        return (s0 > ls ? "..." : "") + new String(buf, s0, s1 - s0, StandardCharsets.UTF_8) + (s1 < e ? "..." : "");
    }

    /** Counts newlines in {@code [st.countedUpTo, upTo)} (relative to base) so a window can be dropped. */
    private static void advanceLines(State st, byte[] buf, long base, int upTo) {
        for (int i = (int) (st.countedUpTo - base); i < upTo; i++) if (buf[i] == '\n') st.lineNo++;
        st.countedUpTo = base + upTo;
    }

    /** Windowed scan of a large file; returns nanoseconds spent searching (reads accumulate into fo.readNs). */
    private static long scanStreaming(State st, FileChannel ch, GrepScanner.FileOut fo, long t0) throws IOException {
        int m = st.q.needle.length;
        int cap = (int) Math.min(Integer.MAX_VALUE - 16, Math.max((long) st.o.windowBytes, 4L * m + 16));
        byte[] buf = new byte[cap];
        int len = 0;
        long base = 0;
        boolean eof = false;
        boolean first = true;
        long searchNs = 0;
        fo.readNs += System.nanoTime() - t0;
        while (true) {
            long r0 = System.nanoTime();
            while (len < buf.length) {
                int n = ch.read(ByteBuffer.wrap(buf, len, buf.length - len));
                if (n < 0) { eof = true; break; }
                len += n;
            }
            long r1 = System.nanoTime();
            fo.readNs += r1 - r0;
            if (first) { fo.binary = GrepScanner.hasNulInHead(buf, len); first = false; }
            if (eof) {
                if (len >= m) searchWindow(st, buf, len, base, len - m + 1, true);
                searchNs += System.nanoTime() - r1;
                break;
            }
            int limitStart = len - m + 1;             // every hit starting here is fully visible
            int newBase = limitStart;
            int nl = lastNewline(buf, limitStart);
            if (nl >= limitStart / 2) newBase = nl + 1; // start the next window on a line boundary
            if (!st.full()) searchWindow(st, buf, len, base, newBase, false);
            if (st.full()) { searchNs += System.nanoTime() - r1; break; }
            advanceLines(st, buf, base, newBase);
            System.arraycopy(buf, newBase, buf, 0, len - newBase);
            len -= newBase;
            base += newBase;
            searchNs += System.nanoTime() - r1;
        }
        return searchNs;
    }

    private static int lastNewline(byte[] buf, int before) {
        for (int i = before - 1; i >= 0; i--) if (buf[i] == '\n') return i;
        return -1;
    }

    // ---------------------------------------------------------------------------------------
    // Strict UTF-8 validity (only run for files that contain a hit)
    // ---------------------------------------------------------------------------------------

    private static CharsetDecoder strictDecoder() {
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    }

    /** True if {@code data[0, len)} is valid UTF-8; decodes into a small reusable buffer, no big allocation. */
    static boolean validUtf8(byte[] data, int len) {
        CharsetDecoder d = strictDecoder();
        ByteBuffer in = ByteBuffer.wrap(data, 0, len);
        CharBuffer out = CharBuffer.allocate(8192);
        while (true) {
            CoderResult r = d.decode(in, out, true);
            if (r.isError()) return false;
            if (r.isOverflow()) { out.clear(); continue; }
            r = d.flush(out);
            return !r.isError();
        }
    }

    /** Streaming variant for files too large to hold: validates the whole file in 1 MB chunks. */
    static boolean validUtf8(Path path) throws IOException {
        CharsetDecoder d = strictDecoder();
        ByteBuffer in = ByteBuffer.allocate(1 << 20);
        CharBuffer out = CharBuffer.allocate(8192);
        try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
            boolean eof = false;
            while (!eof) {
                eof = ch.read(in) < 0;
                in.flip();
                while (true) {
                    CoderResult r = d.decode(in, out, eof);
                    if (r.isError()) return false;
                    if (r.isOverflow()) { out.clear(); continue; }
                    break;
                }
                in.compact();
            }
        }
        return !d.flush(out).isError();
    }
}
