// @file_purpose Pure scoring logic for the retrieval eval harness (docs/evaluation.md): parse eval file, score hits, compute MRR.
// @keywords EvalPair EvalResult EvalSummary parseEvalFile parseEvalLines score findRank MRR hitAt5 hitAt10 hitAt20
package lynxindex;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Stateless scoring utilities for the retrieval eval harness (docs/evaluation.md).
 * No Meilisearch dependency — all public methods are unit-testable in isolation.
 */
public class EvalScorer {

    /** One query→expected-path pair from the eval file. */
    public record EvalPair(int number, String query, List<String> expectedPaths, String note, String keywords) {
        /** Single-expected-path pair without keywords (backward compatible). */
        public EvalPair(int number, String query, String expectedPath, String note) {
            this(number, query, List.of(expectedPath), note, "");
        }
        /** Single-expected-path pair with keywords. */
        public EvalPair(int number, String query, String expectedPath, String note, String keywords) {
            this(number, query, List.of(expectedPath), note, keywords);
        }
        /** The first (primary) expected path. */
        public String expectedPath() { return expectedPaths.get(0); }
        /** Keywords if present, else the query text. */
        public String keywordsOrQuery() {
            return keywords == null || keywords.isBlank() ? query : keywords;
        }
    }

    /** Per-query scoring result. rank is 1-based; 0 means MISS (not found in top-20). */
    public record EvalResult(int number, String query, String expectedPath,
                              int rank, boolean hitAt5, boolean hitAt10, boolean hitAt20) {}

    /** Aggregate summary across all pairs. */
    public record EvalSummary(
            List<EvalResult> results,
            int total,
            int hitsAt5,
            int hitsAt10,
            int hitsAt20,
            double hitRate5,
            double hitRate10,
            double hitRate20,
            double mrr
    ) {}

    /**
     * Parses the canonical Markdown eval table (eval_sets/*.md format).
     * Columns: # | Query | Expected path | Note, or with the optional keywords column
     * # | Query | Keywords | Expected path | Note (detected from the header row; absent/empty keywords = use query).
     */
    public static List<EvalPair> parseEvalFile(Path path) throws IOException {
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        return parseEvalLines(lines);
    }

    /**
     * Parses eval pairs from pre-split lines. Exposed for unit testing.
     */
    public static List<EvalPair> parseEvalLines(List<String> lines) {
        List<EvalPair> pairs = new ArrayList<>();
        boolean hasKeywords = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("|")) continue;
            String[] cells = trimmed.split("\\|", -1);
            // Layout: "" | # | Query | Expected path | Note | ""
            if (cells.length < 5) continue;
            String numStr = cells[1].trim();
            if (numStr.equals("#")) {
                hasKeywords = cells.length > 3 && cells[3].trim().equalsIgnoreCase("Keywords");
                continue;
            }
            if (numStr.startsWith("---") || numStr.isBlank()) continue;
            int num;
            try { num = Integer.parseInt(numStr); } catch (NumberFormatException e) { continue; }
            String query       = cells[2].trim();
            int o = hasKeywords ? 1 : 0;
            if (cells.length < 5 + o) continue;
            String keywords    = hasKeywords ? cells[3].trim() : "";
            String expectedRaw = cells[3 + o].trim();
            List<String> expected = splitExpected(expectedRaw);
            String note        = cells.length > 4 + o ? cells[4 + o].trim() : "";
            if (query.isEmpty() || expected.isEmpty()) continue;
            pairs.add(new EvalPair(num, query, expected, note, keywords));
        }
        return pairs;
    }

    /**
     * Splits the "Expected path" cell into one or more paths: several acceptable files are separated by ';'
     * (any hit counts, rank = best). Backtick quotes and whitespace are stripped.
     */
    public static List<String> splitExpected(String cell) {
        List<String> out = new ArrayList<>();
        for (String part : cell.split(";")) {
            String p = part.trim();
            p = p.replaceAll("^`+|`+$", "").trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    private static final java.util.regex.Pattern SOURCE_HEADER =
        java.util.regex.Pattern.compile("^\\s*Source(?: project)?:\\s*`([^`]+)`");

    /** The source named by a "Source project: `name`" (or "Source: `name`") header line, or null. */
    public static String parseSource(List<String> lines) {
        for (String line : lines) {
            java.util.regex.Matcher m = SOURCE_HEADER.matcher(line);
            if (m.find()) return m.group(1).trim();
        }
        return null;
    }

    /** Mean / min / max / population standard deviation of a series of run values. */
    public record Stats(double mean, double min, double max, double std) {
        public static Stats of(double[] v) {
            if (v.length == 0) return new Stats(0, 0, 0, 0);
            double sum = 0, mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
            for (double d : v) { sum += d; mn = Math.min(mn, d); mx = Math.max(mx, d); }
            double mean = sum / v.length, var = 0;
            for (double d : v) var += (d - mean) * (d - mean);
            return new Stats(mean, mn, mx, Math.sqrt(var / v.length));
        }
    }

    /** Pools several summaries (one per eval file) into one micro-averaged summary. */
    public static EvalSummary aggregate(List<EvalSummary> parts) {
        List<EvalResult> all = new ArrayList<>();
        int total = 0, h5 = 0, h10 = 0, h20 = 0;
        double rr = 0;
        for (EvalSummary s : parts) {
            all.addAll(s.results());
            total += s.total(); h5 += s.hitsAt5(); h10 += s.hitsAt10(); h20 += s.hitsAt20();
            rr += s.mrr() * s.total();
        }
        return new EvalSummary(all, total, h5, h10, h20,
            total > 0 ? (double) h5 / total : 0, total > 0 ? (double) h10 / total : 0,
            total > 0 ? (double) h20 / total : 0, total > 0 ? rr / total : 0);
    }

    /**
     * Scores all pairs against a live searcher.
     *
     * @param pairs    eval pairs from {@link #parseEvalFile}
     * @param searcher (query) → ordered list of result paths; must not throw
     */
    public static EvalSummary score(List<EvalPair> pairs, Function<String, List<String>> searcher) {
        return scorePairs(pairs, p -> searcher.apply(p.query()));
    }

    /** Like {@link #score} but the searcher receives the whole pair (query and keywords). */
    public static EvalSummary scorePairs(List<EvalPair> pairs, Function<EvalPair, List<String>> searcher) {
        List<EvalResult> results = new ArrayList<>();
        double reciprocalRankSum = 0.0;
        int hitsAt5 = 0, hitsAt10 = 0, hitsAt20 = 0;

        for (EvalPair pair : pairs) {
            List<String> paths = searcher.apply(pair);
            int rank = findRank(paths, pair.expectedPaths());
            boolean h5  = rank > 0 && rank <= 5;
            boolean h10 = rank > 0 && rank <= 10;
            boolean h20 = rank > 0 && rank <= 20;
            if (h5)  hitsAt5++;
            if (h10) hitsAt10++;
            if (h20) hitsAt20++;
            if (rank > 0) reciprocalRankSum += 1.0 / rank;
            results.add(new EvalResult(pair.number(), pair.query(), String.join("; ", pair.expectedPaths()), rank, h5, h10, h20));
        }

        int total = pairs.size();
        double hitRate5  = total > 0 ? (double) hitsAt5  / total : 0.0;
        double hitRate10 = total > 0 ? (double) hitsAt10 / total : 0.0;
        double hitRate20 = total > 0 ? (double) hitsAt20 / total : 0.0;
        double mrr       = total > 0 ? reciprocalRankSum / total : 0.0;

        return new EvalSummary(results, total, hitsAt5, hitsAt10, hitsAt20, hitRate5, hitRate10, hitRate20, mrr);
    }

    /**
     * Returns the 1-based rank of {@code expectedPath} in {@code paths}, or 0 if not found.
     * Matching: exact OR path ends with "/" + expectedPath (handles source-prefixed paths like
     * "linux/sound/pci/file.c" matching expected "sound/pci/file.c").
     */
    public static int findRank(List<String> paths, String expectedPath) {
        for (int i = 0; i < paths.size(); i++) {
            String p = paths.get(i);
            if (p.equals(expectedPath) || p.endsWith("/" + expectedPath)) {
                return i + 1;
            }
        }
        return 0;
    }

    /** Best (lowest) 1-based rank over several acceptable expected paths; 0 if none is found. */
    public static int findRank(List<String> paths, List<String> expectedPaths) {
        int best = 0;
        for (String e : expectedPaths) {
            int r = findRank(paths, e);
            if (r > 0 && (best == 0 || r < best)) best = r;
        }
        return best;
    }
}
