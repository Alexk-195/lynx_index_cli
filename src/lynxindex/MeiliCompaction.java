// @file_purpose Policy and logging for Meilisearch index compaction after bulk loads (ticket 2790)
// @keywords Meilisearch compact compaction reindex refresh bulk load index size freed pages threshold
package lynxindex;

import java.io.IOException;

/** Decides when to compact the Meilisearch index and runs it, never failing the caller. */
public final class MeiliCompaction {
    private MeiliCompaction() {}

    /** A push of more than this share of the index triggers a compaction. */
    public static final double PUSH_SHARE_THRESHOLD = 0.10;

    /** True when {@code pushed} documents are more than 10% of the {@code totalDocs} now in the index. */
    public static boolean worthCompacting(long pushed, long totalDocs) {
        return pushed > 0 && totalDocs > 0 && pushed > totalDocs * PUSH_SHARE_THRESHOLD;
    }

    /**
     * Compacts the index and logs the pre/post size reported by Meilisearch. Failure (old Meilisearch
     * without the route, no free disk) is a warning only: the index stays correct, just larger.
     *
     * @return true when the compaction succeeded
     */
    public static boolean run(MeiliClient meili, String indexName, ConsoleOutput console) {
        console.println("Compacting Meilisearch index '" + indexName + "' ...");
        try {
            MeiliClient.CompactResult r = meili.compactIndex(indexName);
            console.println("Index '" + indexName + "' compacted: " + r.preSize() + " -> " + r.postSize());
            return true;
        } catch (IOException e) {
            console.printWarning("compaction of '" + indexName + "' failed: " + e.getMessage()
                + " (index is unchanged; run '" + PN.compact + "' later)");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            console.printError("Compaction interrupted.");
        }
        return false;
    }

    /** Human-readable byte size (MiB/GiB), as shown on the status line. */
    public static String formatBytes(long bytes) {
        if (bytes >= 1L << 30) return String.format("%.2f GiB", bytes / (double) (1L << 30));
        if (bytes >= 1L << 20) return String.format("%.1f MiB", bytes / (double) (1L << 20));
        return String.format("%d KiB", bytes >> 10);
    }
}
