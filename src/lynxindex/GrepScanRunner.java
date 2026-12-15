// @file_purpose Ordered parallel multi-file driver of the grep engine: sliding-window worker scan consumed in input order, aggregation into Result and Profile, early stop, deadline, peak heap.
// @keywords GrepScanRunner OrderedParallelScan DeadlineException CancelledException perSource truncated earlyStop timedOut peakHeap MemoryPoolMXBean progress callback ticket 1973 2300 2340
package lynxindex;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import lynxindex.GrepScanner.FileOut;
import lynxindex.GrepScanner.Item;
import lynxindex.GrepScanner.Match;
import lynxindex.GrepScanner.Options;
import lynxindex.GrepScanner.Profile;
import lynxindex.GrepScanner.Progress;
import lynxindex.GrepScanner.Result;

/** Implementation of {@link GrepScanner#scan}. */
final class GrepScanRunner {

    private GrepScanRunner() {}

    /**
     * Scans {@code items} (consumed lazily, in order). In list mode stops at {@code o.limit} rows; in
     * count mode scans everything. Worker threads scan files ahead inside a bounded window; results are
     * consumed strictly in input order so the output equals a sequential scan. Does not fill
     * {@code listingNanos} (the caller owns the iterator); {@code listed} reports how many items were handed out.
     *
     * @param progress optional; called on the consuming thread at most every {@code progressEveryMs}
     */
    static Result scan(GrepQuery q, Options o, Iterator<Item> items, int threads,
                              Progress progress, long progressEveryMs, LongSupplier listed) {
        Profile pr = new Profile();
        pr.threads = threads;
        List<Match> matches = new ArrayList<>();
        Map<String, Long> perSource = new LinkedHashMap<>();
        long[] total = {0};
        boolean[] truncated = {false};
        long[] consumed = {0};
        long[] lastProgress = {System.currentTimeMillis()};
        long w0 = System.nanoTime();
        try {
            OrderedParallelScan.<Item, FileOut>run(items, threads, "grep-scan",
                o.deadlineNanos > 0 ? System.nanoTime() + o.deadlineNanos : 0L,
                item -> GrepScanner.scanFile(q, o, item), fo -> {
                    consumed[0]++;
                    if (!fo.ok) { pr.filesSkippedUnreadable++; return true; }
                    pr.filesOpened++;
                    pr.bytesRead += fo.size;
                    if (fo.size > pr.largestFile) pr.largestFile = fo.size;
                    if (fo.streamed) pr.filesStreamed++;
                    if (fo.binary) pr.filesBinary++;
                    pr.readNanos += fo.readNs;
                    pr.searchNanos += fo.searchNs;
                    pr.lineNanos += fo.lineNs;
                    pr.utf8Nanos += fo.utf8Ns;
                    if (fo.hitLines > 0) {
                        if (fo.invalidUtf8 && !o.nonUtf8) {
                            pr.filesSkippedNonUtf8++;
                        } else {
                            if (fo.invalidUtf8) pr.filesIncludedNonUtf8++;
                            pr.filesWithHits++;
                            if (o.countOnly) {
                                total[0] += fo.hitLines;
                                perSource.merge(fo.source, fo.hitLines, Long::sum);
                            } else {
                                for (Match mt : fo.matches) {
                                    matches.add(mt);
                                    total[0]++;
                                    perSource.merge(fo.source, 1L, Long::sum);
                                    if (matches.size() >= o.limit) {
                                        truncated[0] = true;
                                        pr.earlyStop = true;
                                        pr.earlyStopAfterFiles = consumed[0];
                                        return false;
                                    }
                                }
                            }
                        }
                    }
                    if (progress != null) {
                        long now = System.currentTimeMillis();
                        if (now - lastProgress[0] >= progressEveryMs) {
                            lastProgress[0] = now;
                            progress.update(pr.filesOpened, matches.size());
                        }
                    }
                    return true;
                });
        } catch (OrderedParallelScan.DeadlineException e) {
            // Ticket 2300: bounded scan ran out of wall time; return what was found so far.
            pr.timedOut = true;
        } catch (CancelledException e) {
            // Ticket 1973: grep only reads, so it can stop anywhere; say how far it got.
            throw new CancelledException("stopped after " + consumed[0] + " file(s) scanned ("
                + (o.countOnly ? total[0] : matches.size()) + " match(es) so far)");
        }
        pr.wallNanos = System.nanoTime() - w0;
        pr.filesListed = listed.getAsLong();
        pr.peakHeapBytes = peakHeap();
        return new Result(matches, perSource, total[0], truncated[0] || pr.timedOut, pr);
    }

    private static long peakHeap() {
        long sum = 0;
        for (MemoryPoolMXBean b : ManagementFactory.getMemoryPoolMXBeans()) {
            if (b.getType() == MemoryType.HEAP && b.getPeakUsage() != null) sum += b.getPeakUsage().getUsed();
        }
        return sum;
    }
}
