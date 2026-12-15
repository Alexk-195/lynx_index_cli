// @file_purpose Pure count-diff logic for the verify command: compare SQLite chunk counts vs Meili doc counts per source.
// @keywords verify SQLite Meili facetDistribution chunk delta SourceResult compare
package lynxindex;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Stateless count-diff utilities for the {@code verify} command (ticket 1430).
 * No Meilisearch or SQLite dependency — all methods are unit-testable in isolation.
 */
public class VerifyScorer {

    /** Per-source comparison result. */
    public record SourceResult(
            String source,
            long sqliteCount,
            long meiliCount,
            boolean ok) {

        public long delta() { return meiliCount - sqliteCount; }

        public String statusLabel() {
            if (ok) return "ok";
            long d = delta();
            return "MISMATCH " + (d >= 0 ? "+" : "") + d;
        }
    }

    /**
     * Compares SQLite chunk counts to Meili doc counts per source.
     * Sources present in {@code sqliteCounts} but absent in {@code meiliCounts} are mismatches
     * (meiliCount = 0). Sources in Meili but not SQLite are ignored (they would be caught by
     * other checks; verify is driven by the SQLite source of truth).
     *
     * @param sqliteCounts map from source name → SQLite chunk count
     * @param meiliCounts  map from source name → Meili document count (from facetDistribution)
     * @return ordered list of SourceResult, one per SQLite source
     */
    public static List<SourceResult> compare(
            Map<String, Long> sqliteCounts,
            Map<String, Long> meiliCounts) {

        Set<String> sources = new TreeSet<>(sqliteCounts.keySet());
        List<SourceResult> results = new ArrayList<>(sources.size());
        for (String src : sources) {
            long sqlite = sqliteCounts.get(src);
            long meili  = meiliCounts.getOrDefault(src, 0L);
            results.add(new SourceResult(src, sqlite, meili, sqlite == meili));
        }
        return results;
    }

    /** Returns true when all results are ok (no mismatches). */
    public static boolean allOk(List<SourceResult> results) {
        return results.stream().allMatch(SourceResult::ok);
    }

    /** Returns only the mismatched results. */
    public static List<SourceResult> mismatches(List<SourceResult> results) {
        return results.stream().filter(r -> !r.ok()).toList();
    }
}
