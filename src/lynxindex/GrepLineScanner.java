// @file_purpose Line-based grep path (regex, ignore-case, empty pattern): strict UTF-8 decode, per-line regex, streaming of very large files, long-line shortening.
// @keywords GrepLineScanner scanLineBased scanLines scanStreamingLines LineSink InterruptibleChars shown line splitting CRLF lone CR deadline interrupt backtracking guard 64 KB chunks ticket 2340 single open BOM from buffer ticket 3021
package lynxindex;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lynxindex.GrepScanner.FileOut;
import lynxindex.GrepScanner.Item;
import lynxindex.GrepScanner.Match;
import lynxindex.GrepScanner.Options;

/** Line-based scan of one file for {@link GrepScanner}; see its class comment for the line splitting rule. */
final class GrepLineScanner {

    private GrepLineScanner() {}

    /** Line-based path (regex, ignore-case, empty pattern): pre-filter, decode, regex per line. */
    static void scanLineBased(GrepQuery q, Options o, Item item, FileOut fo, long t0) throws IOException {
        Path path = item.diskPath();
        List<Match> out = new ArrayList<>();
        // Ticket 2950: a UTF-16/32 file is searched through its UTF-8 view (never streamed; bounded by max_file_kb).
        // Ticket 3021: the file is opened once; the BOM is read from the head of the buffer (or of the open channel).
        byte[] data;
        if (fo.size > o.streamThreshold) {
            try (FileChannel ch = FileChannel.open(path, StandardOpenOption.READ)) {
                if (!TextFileReader.hasWideBom(ch)) {
                    fo.streamed = true;
                    long hits = scanStreamingLines(q, o, ch, item.nodePath(), out, fo, t0);
                    fo.hitLines = hits;
                    if (hits > 0) {
                        long u0 = System.nanoTime();
                        fo.invalidUtf8 = !BufferSearch.validUtf8(path);
                        fo.utf8Ns = System.nanoTime() - u0;
                    }
                    fo.matches = out;
                    return;
                }
                data = TextFileReader.grepView(Channels.newInputStream(ch).readAllBytes());
            }
        } else {
            data = Files.readAllBytes(path);
            data = TextFileReader.grepView(data);
        }
        long t1 = System.nanoTime();
        fo.readNs = t1 - t0;
        fo.size = data.length;
        fo.binary = GrepScanner.hasNulInHead(data, data.length);
        if (!q.rejects(data)) {
            String text;
            long u0 = System.nanoTime();
            try {
                text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException e) {
                fo.invalidUtf8 = true;
                text = new String(data, StandardCharsets.UTF_8); // lenient: only to learn whether there is a hit
            }
            fo.utf8Ns = System.nanoTime() - u0;
            fo.hitLines = scanLines(q.regex, text, item.nodePath(), o, out);
        }
        fo.searchNs = System.nanoTime() - t1 - fo.utf8Ns;
        fo.matches = out;
    }

    /**
     * Line splitting rule: lines end at {@code \n}; a {@code \r} directly before it is not part of the
     * line; a lone {@code \r} is ordinary text. Returns the number of matching lines found (list mode
     * stops at the limit, count mode counts all).
     */
    static long scanLines(Pattern regex, String text, String nodePath, Options o, List<Match> out) {
        // A bounded scan (MCP) matches through a view that aborts when the worker is interrupted,
        // so a pathological regex cannot keep burning CPU after the deadline.
        Matcher m = o.deadlineNanos > 0 ? regex.matcher(new InterruptibleChars(text)) : regex.matcher(text);
        int n = text.length();
        int i = 0;
        int lineNo = 0;
        long hits = 0;
        while (i < n) {
            int j = text.indexOf('\n', i);
            int next = j < 0 ? n : j + 1;
            int end = j < 0 ? n : j;
            if (end > i && text.charAt(end - 1) == '\r') end--;
            lineNo++;
            m.region(i, end);
            if (m.find()) {
                hits++;
                if (!o.countOnly) {
                    out.add(new GrepScanner.Match(nodePath, lineNo, shown(text, i, end, m.start())));
                    if (out.size() >= o.limit) return hits;
                }
            }
            i = next;
        }
        return hits;
    }

    /** CharSequence over a String that throws once the current thread is interrupted (regex backtracking guard). */
    private static final class InterruptibleChars implements CharSequence {
        private final String s;
        InterruptibleChars(String s) { this.s = s; }
        @Override public int length() { return s.length(); }
        @Override public char charAt(int i) {
            if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("grep deadline reached");
            return s.charAt(i);
        }
        @Override public CharSequence subSequence(int a, int b) { return new InterruptibleChars(s.substring(a, b)); }
        @Override public String toString() { return s; }
    }

    /** Line text for a hit at {@code hit}; lines above {@link GrepScanner#LONG_LINE} chars become a window around the hit. */
    private static String shown(String text, int ls, int e, int hit) {
        if (e - ls <= GrepScanner.LONG_LINE) return text.substring(ls, e);
        int s0 = Math.max(ls, hit - GrepScanner.MAX_SHOWN / 2);
        int s1 = Math.min(e, s0 + GrepScanner.MAX_SHOWN);
        return (s0 > ls ? "..." : "") + text.substring(s0, s1) + (s1 < e ? "..." : "");
    }

    /** Matches the lines of a streamed file one by one; remembers hits and whether the limit was reached. */
    private static final class LineSink {
        final Matcher m;
        final Options o;
        final String nodePath;
        final List<Match> out;
        byte[] buf = new byte[1 << 12];
        int len;
        int lineNo;
        long hits;
        boolean done;
        final boolean bounded;

        LineSink(GrepQuery q, Options o, String nodePath, List<Match> out) {
            this.m = q.regex.matcher("");
            this.bounded = o.deadlineNanos > 0;
            this.o = o;
            this.nodePath = nodePath;
            this.out = out;
        }

        /** Appends bytes of the current (still unterminated) line. */
        void add(byte[] src, int off, int n) {
            if (len + n > buf.length) buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, len + n));
            System.arraycopy(src, off, buf, len, n);
            len += n;
        }

        /** Terminates the current line (a trailing CR is dropped) and matches it. */
        void endLine() {
            if (len > 0 && buf[len - 1] == '\r') len--;
            String text = new String(buf, 0, len, StandardCharsets.UTF_8); // lenient; validity checked by the caller
            len = 0;
            lineNo++;
            if ((bounded ? m.reset(new InterruptibleChars(text)) : m.reset(text)).find()) {
                hits++;
                if (!o.countOnly) {
                    out.add(new GrepScanner.Match(nodePath, lineNo, shown(text, 0, text.length(), m.start())));
                    if (out.size() >= o.limit) done = true;
                }
            }
        }
    }

    /**
     * Very large files on the line-based path: read in 64 KB chunks and split at {@code \n}. Memory is
     * bounded by the longest line. Returns the number of matching lines; validity of a hit file is
     * checked afterwards by the caller.
     */
    private static long scanStreamingLines(GrepQuery q, Options o, FileChannel ch, String nodePath, List<Match> out,
                                           FileOut fo, long t0) throws IOException {
        LineSink sink = new LineSink(q, o, nodePath, out);
        byte[] chunk = new byte[1 << 16];
        boolean first = true;
        long loopStart = System.nanoTime();
        long readNs = 0;
        try (InputStream in = Channels.newInputStream(ch)) {
            fo.readNs = loopStart - t0;
            while (!sink.done) {
                long r0 = System.nanoTime();
                int n = in.readNBytes(chunk, 0, chunk.length);
                readNs += System.nanoTime() - r0;
                if (first) { fo.binary = GrepScanner.hasNulInHead(chunk, n); first = false; }
                int start = 0;
                for (int k = 0; k < n && !sink.done; k++) {
                    if (chunk[k] != '\n') continue;
                    sink.add(chunk, start, k - start);
                    sink.endLine();
                    start = k + 1;
                }
                if (!sink.done) sink.add(chunk, start, n - start);
                if (n < chunk.length) break; // EOF
            }
            if (!sink.done && sink.len > 0) sink.endLine(); // last line without terminator
        }
        fo.readNs += readNs;
        fo.searchNs = Math.max(0, System.nanoTime() - loopStart - readNs);
        return sink.hits;
    }
}
