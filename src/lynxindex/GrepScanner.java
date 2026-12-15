// @file_purpose Public entry point of the grep engine (records, options, profile, ordered parallel scan, per-file dispatch); the single scan engine behind the CLI grep command: byte pre-filter, whole-buffer fixed search, line-based regex, strict UTF-8 policy, count mode, profiling counters.
// @keywords GrepLineScanner GrepScanRunner split ticket 2340 GrepScanner grep Options GrepQuery Result Profile prefilter required literal needle Latin1 indexOf multi-line needle lone CR line splitting LF only CRLF count mode non_utf8 skip strict UTF-8 profile peak heap ordered parallel scan tickets 1870 1880 1890
package lynxindex;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Scans files for a regex / literal and returns the matching lines in input order. One engine for
 * the whole {@code grep} command (the former exact-match command was merged into it by ticket 1890).
 *
 * <p>Semantics: a file that cannot be read contributes nothing; files that contain a hit but are not
 * valid UTF-8 are skipped (and counted) unless {@link Options#nonUtf8} is set, in which case the line
 * text is decoded leniently; results are ordered by input (path) order then line number; one result
 * row per matching line. <b>Line splitting rule (one for all paths):</b> a line ends at {@code \n}
 * only, a {@code \r} directly before the {@code \n} is not part of the line text and a lone
 * {@code \r} does not split lines. Speed comes from
 * <ol>
 *   <li>a raw-bytes pre-filter: a file that cannot contain the literal (or the longest literal run
 *       required by a simple regex) is rejected with one vectorised search, before any decoding;</li>
 *   <li>case-sensitive {@code --fixed}: {@link BufferSearch}, a whole-buffer byte search that also
 *       supports multi-line needles and never decodes or splits the file;</li>
 *   <li>a bounded thread pool scanning files in a sliding window, consumed strictly in order so
 *       output is deterministic and {@code --limit} stops the scan early.</li>
 * </ol>
 * Everything else (regex, {@code --ignore_case}) is line based: strict UTF-8 decode, then the
 * regex per line.
 */
public final class GrepScanner {

    private GrepScanner() {}

    /** One matching line: project-prefixed path, 1-based line number, (possibly shortened) line text. */
    public record Match(String path, int line, String text) {}

    /** A file to scan: its project-prefixed node path and its on-disk location. */
    public record Item(String nodePath, Path diskPath) {}

    /** Receives progress callbacks for long scans. */
    public interface Progress { void update(long filesScanned, int matches); }

    /** Query-independent run options. */
    public static final class Options {
        final boolean nonUtf8;
        final boolean countOnly;
        final int limit;
        /** Files larger than this are streamed (windows / line by line) instead of loaded whole. */
        long streamThreshold = defaultStreamThreshold();
        /** Window size of the streaming whole-buffer path. */
        int windowBytes = defaultWindowBytes();
        /** Wall-time bound of the whole scan in nanoseconds; 0 = unbounded (CLI). Set for MCP calls (ticket 2300). */
        long deadlineNanos;

        /** {@code limit <= 0} still returns the first match (legacy behaviour). */
        public Options(boolean nonUtf8, boolean countOnly, int limit) {
            this.nonUtf8 = nonUtf8;
            this.countOnly = countOnly;
            this.limit = Math.max(1, limit);
        }

        /** Bounds the scan to {@code seconds} of wall time; {@code <= 0} = unbounded. */
        public Options maxSeconds(long seconds) {
            this.deadlineNanos = seconds > 0 ? seconds * 1_000_000_000L : 0;
            return this;
        }

        /** Test hook: force the streaming paths with small windows. */
        public Options streaming(long threshold, int window) {
            this.streamThreshold = threshold;
            this.windowBytes = window;
            return this;
        }
    }

    /** The streaming threshold of a scan ({@code -Dlynx.grep.stream_threshold}, default 16 MB); the grep index writer reads files the same way. */
    static long defaultStreamThreshold() { return Long.getLong("lynx.grep.stream_threshold", 16L * 1024 * 1024); }

    /** The window size of the streaming whole-buffer path ({@code -Dlynx.grep.window}, default 8 MB). */
    static int defaultWindowBytes() { return Integer.getInteger("lynx.grep.window", 8 * 1024 * 1024); }

    /** Aggregated counters and timers. Times are CPU-nanoseconds summed over worker threads, except wall/listing. */
    public static final class Profile {
        public long wallNanos, listingNanos, readNanos, searchNanos, lineNanos, utf8Nanos;
        public long filesListed, filesOpened, filesSkippedUnreadable, filesBinary,
            filesSkippedNonUtf8, filesIncludedNonUtf8, filesWithHits, filesStreamed;
        public long bytesRead, largestFile;
        public int threads;
        public boolean earlyStop;
        /** True when the scan hit the wall-time bound ({@link Options#maxSeconds}) and the result is partial. */
        public boolean timedOut;
        public long earlyStopAfterFiles;
        public long peakHeapBytes;
    }

    /** Outcome of a scan. {@code perSource} maps source name to number of matching lines (files that count). */
    public record Result(List<Match> matches, Map<String, Long> perSource, long totalLines,
                         boolean truncated, Profile profile) {}

    /** Per-file worker output. */
    static final class FileOut {
        boolean ok;
        String source;
        long size;
        boolean binary, streamed, invalidUtf8;
        long hitLines;
        List<Match> matches = List.of();
        long readNs, searchNs, lineNs, utf8Ns;
    }

    /** Lines longer than this (bytes / chars) are shown as a window of {@link #MAX_SHOWN} around the hit.
     *  Kept here, not in GrepQuery: BufferSearch already depends on GrepScanner and the query logic needs neither. */
    static final int LONG_LINE = 2048;
    static final int MAX_SHOWN = 1024;

    // Query compilation lives in GrepQuery (ticket 2090); thin delegates keep the API.
    /** @see GrepQuery#compile */
    public static GrepQuery compile(String pattern, boolean fixed, boolean ignoreCase) {
        return GrepQuery.compile(pattern, fixed, ignoreCase);
    }

    /** @see GrepQuery#regexNeedsNewline */
    public static boolean regexNeedsNewline(String re) { return GrepQuery.regexNeedsNewline(re); }

    /** @see GrepQuery#requiredLiteral */
    public static String requiredLiteral(String re) { return GrepQuery.requiredLiteral(re); }


    // ---------------------------------------------------------------------------------------
    // Single-file scan
    // ---------------------------------------------------------------------------------------

    /** Scans one file; never throws (unreadable files yield ok=false and no matches). */
    static FileOut scanFile(GrepQuery q, Options o, Item item) {
        FileOut fo = new FileOut();
        fo.source = sourceOf(item.nodePath());
        try {
            long t0 = System.nanoTime();
            BasicFileAttributes attrs = Files.readAttributes(item.diskPath(), BasicFileAttributes.class);
            if (!attrs.isRegularFile()) return fo;
            fo.size = attrs.size();
            if (q.needle != null) BufferSearch.scanFile(q, o, item, fo, t0);
            else GrepLineScanner.scanLineBased(q, o, item, fo, t0);
            fo.ok = true;
        } catch (IOException | RuntimeException e) {
            fo.ok = false;
            fo.matches = List.of();
            fo.hitLines = 0;
        }
        return fo;
    }

    static boolean hasNulInHead(byte[] buf, int len) {
        int n = Math.min(len, 8192);
        for (int i = 0; i < n; i++) if (buf[i] == 0) return true;
        return false;
    }

    /** Source (project) name of a project-prefixed node path. */
    static String sourceOf(String nodePath) {
        int i = nodePath.indexOf('/');
        return i < 0 ? nodePath : nodePath.substring(0, i);
    }

    // ---------------------------------------------------------------------------------------
    // Ordered parallel scan
    // ---------------------------------------------------------------------------------------

    /**
     * Scans {@code items} (consumed lazily, in order). In list mode stops at {@code o.limit} rows; in
     * count mode scans everything. Results are consumed strictly in input order, so the output equals a
     * sequential scan. See {@link GrepScanRunner}.
     *
     * @param progress optional; called on the consuming thread at most every {@code progressEveryMs}
     */
    public static Result scan(GrepQuery q, Options o, Iterator<Item> items, int threads,
                              Progress progress, long progressEveryMs, LongSupplier listed) {
        return GrepScanRunner.scan(q, o, items, threads, progress, progressEveryMs, listed);
    }
}
