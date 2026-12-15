// @file_purpose Facet line and weak-result line text of the search command (counts per source/ext)
// @keywords search facet line weak result scope text counts source ext top values
// Helper of SearchCommand (not a command); SearchCommand keeps thin delegates for its callers.

package lynxindex.commands;
import lynxindex.*;

import java.util.ArrayList;
import java.util.List;

/** Text of the facet line (ticket 2590) and the weak-result line (ticket 2580) of {@link SearchCommand}. */
final class SearchFacetLines {
    private SearchFacetLines() {}

    /** Facets of the facet line (ticket 2590): source and ext only (type is left out, see SEARCH_NOTES). */
    static final List<String> FACETS = List.of("source", "ext");

    /** Values shown per facet in the facet line; the rest is summarised as "+N more". */
    static final int FACET_TOP = 5;

    /**
     * Meilisearch's default faceting.maxValuesPerFacet. Values are cut after an alphabetical sort, so a facet
     * that returns this many values may miss its top values; such a facet is left out of the line.
     */
    static final int FACET_VALUE_CAP = 100;

    /**
     * The facet line (ticket 2590), e.g. {@code Matches by source (chunks, all matches): linux 812, redis 14,
     * +3 more | by ext: .c 700, .h 120}. Per facet of {@link #FACETS}: at most {@link #FACET_TOP} values by
     * count (ties by name), then "+N more". A facet is left out when it has at most one value, when the
     * request already filters it to one value ({@code sourceArg} with one name, any {@code extArg}), or when
     * it reached {@link #FACET_VALUE_CAP}. Returns null when nothing remains or {@code dists} is null.
     */
    public static String facetLine(java.util.Map<String, java.util.Map<String, Long>> dists, String sourceArg,
            String extArg) {
        if (dists == null) return null;
        List<String> parts = new ArrayList<>();
        for (String facet : FACETS) {
            if (facet.equals("source") && SearchFilters.parseSources(sourceArg).size() == 1) continue;
            if (facet.equals("ext") && extArg != null && !extArg.isBlank()) continue;
            java.util.Map<String, Long> values = dists.get(facet);
            if (values == null || values.size() <= 1 || values.size() >= FACET_VALUE_CAP) continue;
            String sb = topValues(values);
            parts.add((parts.isEmpty() ? "Matches by " + facet + " (chunks, all matches): " : "by " + facet + ": ")
                + sb);
        }
        return parts.isEmpty() ? null : String.join(" | ", parts);
    }

    /**
     * Weak result (ticket 2580, reused by 2634): zero hits, or fewer than this many distinct files after
     * collapse (chunk counts mislead, one file can fill them).
     */
    public static final int WEAK_FILES = 3;

    /** Distinct files among the (collapsed or chunk) hits. */
    static int distinctFiles(List<MeiliClient.SearchHit> hits) {
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (MeiliClient.SearchHit h : hits) paths.add(h.path());
        return paths.size();
    }

    /**
     * True when the result is weak: fewer than {@link #WEAK_FILES} distinct files. A {@code limit} below the
     * constant lowers the bar to the limit, so that asking for one file is not a weak result by itself.
     */
    public static boolean isWeak(List<MeiliClient.SearchHit> hits, int limit) {
        return distinctFiles(hits) < Math.min(WEAK_FILES, Math.max(limit, 1));
    }

    /**
     * Describes the active filters, e.g. {@code linux, ext .c, path filter}; null when the search was not
     * scoped (no source, type, ext, date or path/glob filter).
     */
    public static String scopeText(String source, String type, String ext, String dateAfter, String dateBefore,
            boolean globs) {
        List<String> parts = new ArrayList<>();
        List<String> sources = SearchFilters.parseSources(source);
        if (!sources.isEmpty()) parts.add(String.join("+", sources));
        if (type != null && !type.isBlank()) parts.add("type " + type);
        if (ext != null && !ext.isBlank()) parts.add("ext " + ext);
        if ((dateAfter != null && !dateAfter.isBlank()) || (dateBefore != null && !dateBefore.isBlank())) {
            parts.add("date filter");
        }
        if (globs) parts.add("path filter");
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    /**
     * The counts-elsewhere line (ticket 2580), e.g. {@code 0 in linux. Without the filter: redis 14, doxygen 3}.
     * {@code dists} are the facets of the same query with all filters dropped (chunk counts). Dimensions shown:
     * source when a source was given, ext when an ext was given; when neither was given (only type, date or
     * path filters) both. Several dimensions are labelled ("by source: ... | by ext: ..."). A path/type/date
     * filter is only named in {@code scope}, it has no counts. Null {@code dists} gives null.
     */
    public static String weakLine(int files, String scope, java.util.Map<String, java.util.Map<String, Long>> dists,
            String sourceArg, String extArg) {
        if (dists == null) return null;
        boolean bySource = !SearchFilters.parseSources(sourceArg).isEmpty();
        boolean byExt = extArg != null && !extArg.isBlank();
        if (!bySource && !byExt) { bySource = true; byExt = true; }
        List<String> parts = new ArrayList<>();
        for (String facet : FACETS) {
            if (facet.equals("source") ? !bySource : !byExt) continue;
            java.util.Map<String, Long> values = dists.get(facet);
            if (values == null || values.isEmpty() || values.size() >= FACET_VALUE_CAP) continue;
            parts.add((bySource && byExt ? "by " + facet + ": " : "") + topValues(values));
        }
        String counts = parts.isEmpty() ? "no matches" : String.join(" | ", parts);
        return files + " in " + scope + ". Without the filter" + (scope.contains(", ") ? "s" : "") + ": " + counts;
    }

    /** Top {@link #FACET_TOP} values by count (ties by name), then "+N more". */
    static String topValues(java.util.Map<String, Long> values) {
        List<java.util.Map.Entry<String, Long>> sorted = new ArrayList<>(values.entrySet());
        sorted.sort(java.util.Map.Entry.<String, Long>comparingByValue().reversed()
            .thenComparing(java.util.Map.Entry.comparingByKey()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(FACET_TOP, sorted.size()); i++) {
            if (i > 0) sb.append(", ");
            sb.append(sorted.get(i).getKey()).append(' ').append(sorted.get(i).getValue());
        }
        if (sorted.size() > FACET_TOP) sb.append(", +").append(sorted.size() - FACET_TOP).append(" more");
        return sb.toString();
    }
}
